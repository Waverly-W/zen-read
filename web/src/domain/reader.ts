// One open book: the reader page, the position it reports, and saving that position. The
// interface shows `view` and calls the methods; it never talks to the reader or storage itself.
//
// Only real moves are saved: page turns and jumps the user asked for. Restoring, resizing and
// style changes also report a location, but saving those would make the position drift.
import type { AnnotationView, MarkChange, MarkDraft, Outcome, ReadingLocation, SyncFacade, WriterToken } from './contracts';
import { DEFAULT_COLOR } from './annotations';
import type { PreparationMessage } from '../offline/lifecycle';
import { connectReader } from '../reader/connect';
import type { ReaderBuild, ReaderController } from '../reader/controller';
import { AnnotationMapping, type ReaderAnnotation } from '../reader/mapping';
import type { Command, EventMessage, Rect, Reply, SafeStyle, TocItem } from '../reader/protocol';

export type SaveState = 'idle' | 'unsaved' | 'saving' | 'saved' | 'failed' | 'readOnly';
export type SearchHit = { chapter: string; cfi: string; text: string };
export type SearchView = { query: string; state: 'running' | 'done' | 'cancelled' | 'failed'; hits: SearchHit[]; progress: number; truncated: boolean };
/** What was just selected or clicked in the text, with its place in the reader page. */
export type Focus = { kind: 'selection'; cfi: string; text: string; overlaps: string[]; rect: Rect } | { kind: 'mark'; uuid: string; rect: Rect };
export type SessionView = {
  phase: 'opening' | 'updating' | 'ready' | 'failed' | 'closed';
  error: string | null;
  /** The saved position could not be found in this file, so the book opened at the start. */
  positionLost: boolean;
  toc: TocItem[]; chapterHref: string | null; chapterTitle: string | null; fraction: number; page: { current: number; total: number } | null;
  save: SaveState; saveError: string | null;
  search: SearchView | null;
  focus: Focus | null;
  /** The bookmark on the page shown now. */
  bookmark: string | null;
  /** Why the last bookmark was not saved. */
  bookmarkError: string | null;
  link: string | null;
};
export type SessionOptions = {
  facade: SyncFacade & { acquireWriter(ws: string, book: string): Promise<WriterToken | null> };
  build: ReaderBuild; mount: () => HTMLIFrameElement;
  ws: string; book: string; file: Blob; cfi: string | null; style: SafeStyle; annotations: AnnotationView[];
  onPreparation?: (message: PreparationMessage) => void;
  onShortcut?: (action: 'toc' | 'search' | 'style' | 'closePanel') => void;
  onTap?: (x: number) => void;
  /** A mark was saved on this device. */
  onMarked?: () => void;
};
const SAVE_DELAY = 800, MAX_HITS = 500;
const code = (error: unknown): string => error instanceof Error ? error.message : 'UNKNOWN';

export class ReadingSession {
  private current: SessionView = { phase: 'opening', error: null, positionLost: false, toc: [], chapterHref: null, chapterTitle: null, fraction: 0, page: null, save: 'idle', saveError: null, search: null, focus: null, bookmark: null, bookmarkError: null, link: null };
  private readonly listeners = new Set<() => void>();
  private readonly abort = new AbortController();
  private controller?: ReaderController;
  private writer: WriterToken | null = null;
  private mapping?: AnnotationMapping;
  private annotations: AnnotationView[];
  private marking: Promise<unknown> = Promise.resolve();
  private style: SafeStyle;
  private queue: Promise<unknown> = Promise.resolve();
  private turning = false;
  private unsaved: ReadingLocation | null = null;
  private timer?: number;
  private saving?: Promise<boolean>;
  private failure?: string;
  private searchAbort?: AbortController;
  constructor(private readonly options: SessionOptions) { this.annotations = options.annotations; this.style = options.style; }

  get view(): SessionView { return this.current; }
  /** The position that is not in storage yet, for copying it out when saving fails. */
  get unsavedPosition(): ReadingLocation | null { return this.unsaved; }
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private set(change: Partial<SessionView>): void {
    this.current = { ...this.current, ...change };
    for (const listener of [...this.listeners]) listener();
  }

  async open(): Promise<void> {
    try {
      this.writer = await this.options.facade.acquireWriter(this.options.ws, this.options.book);
      if (this.abort.signal.aborted) { await this.writer?.release(); return; }
      if (!this.writer) this.set({ save: 'readOnly' });
      try { await this.load(this.options.cfi); }
      catch (error) {
        if (code(error) !== 'INITIAL_CFI_UNAVAILABLE' || !this.options.cfi) throw error;
        this.controller?.destroy(); this.failure = undefined;
        this.set({ positionLost: true });
        await this.load(null);
      }
      this.set({ phase: 'ready' });
      await this.sendMarks();
    } catch (error) {
      if (this.abort.signal.aborted) return;
      this.set({ phase: 'failed', error: code(error) });
      await this.releaseWriter();
    }
  }
  private async load(cfi: string | null): Promise<void> {
    const { signal } = this.abort;
    this.mapping?.destroy(); this.mapping = undefined;
    this.controller = await connectReader({
      build: this.options.build, mount: this.options.mount, signal, onEvent: this.receive, onPreparation: this.options.onPreparation,
      onUpdating: () => this.set({ phase: 'updating' }), onController: controller => { this.controller = controller; },
    });
    this.set({ phase: 'opening' });
    const file = new File([this.options.file], 'book.epub', { type: 'application/epub+zip' });
    const reply = await this.controller.command({ kind: 'openFile', file, initialCfi: cfi, style: this.style });
    if (reply.status === 'rejected') throw new Error(reply.code);
    const deadline = Date.now() + 40_000;
    while (this.controller.state !== 'ready') {
      signal.throwIfAborted();
      if (this.controller.state === 'failed' || this.controller.state === 'closed') throw new Error(this.failure ?? 'OPEN_FAILED');
      if (Date.now() > deadline) throw new Error('OPEN_TIMEOUT');
      await new Promise(resolve => setTimeout(resolve, 30));
    }
  }

  // --- Reader events ----------------------------------------------------------------------

  private readonly receive = (event: EventMessage): void => {
    const { payload } = event;
    switch (payload.kind) {
      case 'relocated':
        this.set({ chapterHref: payload.chapterHref, chapterTitle: payload.location.chapterTitle, fraction: payload.location.fraction, focus: null });
        if (payload.readingAction) this.moved(payload.location);
        break;
      case 'chapterState': this.set({ page: payload.pages > 0 ? { current: payload.page, total: payload.pages } : null }); break;
      case 'toc': this.set({ toc: payload.items }); break;
      case 'annotationsWanted': if (this.current.phase === 'ready') void this.sendMarks(); break;
      case 'annotationClick': {
        const uuid = this.uuidOf(payload.id);
        if (uuid) this.set({ focus: { kind: 'mark', uuid, rect: payload.rect } });
        break;
      }
      case 'selection': this.set({ focus: { kind: 'selection', cfi: payload.cfi, text: payload.text, rect: payload.rect, overlaps: payload.annotationIds.flatMap(id => this.uuidOf(id) ?? []) } }); break;
      case 'selectionCleared': if (this.current.focus?.kind === 'selection') this.set({ focus: null }); break;
      case 'bookmarkState': if (payload.cfi !== this.current.bookmark) this.set({ bookmark: payload.cfi }); break;
      case 'bookmarkRequest': void this.bookmark(payload); break;
      case 'searchBatch': {
        const { search } = this.current;
        if (!search || search.state !== 'running') break;
        const hits = [...search.hits, ...payload.hits.map(hit => ({ chapter: payload.chapter, ...hit }))];
        this.set({ search: { ...search, hits: hits.slice(0, MAX_HITS), truncated: hits.length > MAX_HITS } });
        if (hits.length > MAX_HITS) this.cancelSearch();
        break;
      }
      case 'searchProgress': if (this.current.search) this.set({ search: { ...this.current.search, progress: payload.fraction } }); break;
      case 'searchEnd': if (this.current.search?.state === 'running') this.set({ search: { ...this.current.search, state: payload.cancelled ? 'cancelled' : 'done', progress: 1 } }); break;
      case 'externalLink': this.set({ link: payload.href }); break;
      // The first Escape or tap only closes the menu at the text.
      case 'shortcut': if (payload.action === 'closePanel' && this.current.focus) this.unfocus(); else this.options.onShortcut?.(payload.action); break;
      case 'tap': if (this.current.focus) this.unfocus(); else this.options.onTap?.(payload.x); break;
      case 'error':
        if (event.requestId !== null && this.current.search?.state === 'running' && this.current.phase === 'ready') this.set({ search: { ...this.current.search, state: 'failed' } });
        else { this.failure = payload.code; if (this.current.phase === 'ready' && event.requestId === null) this.set({ phase: 'failed', error: payload.code }); }
        break;
    }
  };

  // --- Commands ---------------------------------------------------------------------------

  /** The reader takes one ordinary command at a time; the rest wait here. */
  private run(command: Command): Promise<Reply> {
    const task = this.queue.then(() => {
      if (!this.controller || this.current.phase !== 'ready') throw new Error('READER_NOT_READY');
      return this.controller.command(command);
    });
    this.queue = task.catch(() => {});
    return task;
  }
  async turn(direction: -1 | 1): Promise<void> {
    // Holding a key must not queue pages that keep turning after it is released.
    if (this.turning) return;
    this.turning = true;
    try { await this.run({ kind: 'turn', direction, unit: 'page' }); } catch { /* the reader's state shows a failure */ } finally { this.turning = false; }
  }
  jumpToHref(href: string): Promise<boolean> { return this.jump({ kind: 'gotoHref', href }); }
  jumpToCfi(cfi: string): Promise<boolean> { return this.jump({ kind: 'gotoCfi', cfi }); }
  private async jump(command: Command): Promise<boolean> {
    try {
      if ((await this.run(command)).status !== 'completed') return false;
      // The reader does not count commands as reading, but the user did choose this place.
      const reply = await this.run({ kind: 'getLocation' });
      if (reply.status === 'completed' && reply.location) this.moved(reply.location);
      return true;
    } catch { return false; }
  }
  setStyle(style: SafeStyle): void { this.style = style; void this.run({ kind: 'style', value: style }).catch(() => {}); }
  search(query: string): void {
    const text = query.trim();
    if (!text || !this.controller || this.current.phase !== 'ready') return;
    this.searchAbort?.abort();
    this.searchAbort = new AbortController();
    this.set({ search: { query: text, state: 'running', hits: [], progress: 0, truncated: false } });
    this.controller.command({ kind: 'search', query: text }, this.searchAbort.signal).then(reply => {
      if (reply.status === 'rejected' && this.current.search?.query === text) this.set({ search: { ...this.current.search, state: 'failed' } });
    }, () => {});
  }
  cancelSearch(): void {
    this.searchAbort?.abort(); this.searchAbort = undefined;
    if (this.current.search?.state === 'running') this.set({ search: { ...this.current.search, state: 'cancelled' } });
  }
  clearSearch(): void { this.cancelSearch(); this.set({ search: null }); }
  dismissLink(): void { this.set({ link: null }); }
  dismissPositionNotice(): void { this.set({ positionLost: false }); }

  setAnnotations(annotations: AnnotationView[]): void {
    // Every saved page turn reads the list again; painting all marks is only for real changes.
    const same = JSON.stringify(annotations) === JSON.stringify(this.annotations);
    this.annotations = annotations;
    if (!same && this.current.phase === 'ready') void this.sendMarks();
  }
  private scope() { const { session, generation } = this.controller!.context; return { workspace: this.options.ws, bookHash: this.options.book, session, generation }; }
  private uuidOf(id: number): string | null { try { return this.mapping?.uuidFor(id, this.scope()) ?? null; } catch { return null; } }
  private async sendMarks(): Promise<void> {
    if (!this.controller) return;
    try {
      this.mapping ??= new AnnotationMapping(this.scope());
      const marks = this.annotations.flatMap((item): ReaderAnnotation[] => {
        // One odd annotation must not hide all the others.
        if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(item.uuid) || item.cfi.length > 16 * 1024) return [];
        const color = /^[0-9a-f]{6}$/i.test(item.color) ? `#${item.color}` : undefined;
        return [{ uuid: item.uuid, value: item.cfi, type: item.type, ...(color ? { color } : {}), ...(item.note ? { hasReaderNote: true } : {}) }];
      });
      await this.run({ kind: 'marks', value: this.mapping.project(marks, this.scope()) });
    } catch { /* reading goes on without marks; the notes panel still lists them */ }
  }

  // --- Marks ------------------------------------------------------------------------------

  /** Closes the menu at the text and removes the selection it belongs to. */
  unfocus(): void {
    if (this.current.focus?.kind === 'selection') void this.run({ kind: 'clearSelection' }).catch(() => {});
    this.set({ focus: null });
  }
  /** The selected passage as a mark, ready to be saved; it does not need the selection any more. */
  draft(): MarkDraft | null {
    const { focus, chapterTitle, fraction } = this.current;
    return focus?.kind === 'selection' ? { type: 'highlight', cfi: focus.cfi, text: focus.text, chapter: chapterTitle ?? '', color: DEFAULT_COLOR, position: fraction } : null;
  }
  mark(draft: MarkDraft): Promise<Outcome<AnnotationView>> { return this.edit(writer => this.options.facade.submitMark(this.options.ws, writer, draft)); }
  change(uuid: string, change: MarkChange): Promise<Outcome<AnnotationView>> { return this.edit(writer => this.options.facade.changeMark(this.options.ws, writer, uuid, change)); }
  remove(uuids: string[]): Promise<Outcome<null>> { return this.edit(writer => this.options.facade.removeMarks(this.options.ws, writer, uuids)); }
  async toggleBookmark(): Promise<void> {
    const { bookmark } = this.current;
    if (bookmark) { await this.bookmark({ remove: true, cfi: bookmark, excerpt: '', fraction: 0 }); return; }
    try { const reply = await this.run({ kind: 'bookmarkHere' }); if (reply.status === 'rejected') this.set({ bookmarkError: reply.code }); } catch { /* the reader's state shows a failure */ }
  }
  dismissBookmarkError(): void { this.set({ bookmarkError: null }); }
  private async bookmark({ remove, cfi, excerpt, fraction }: { remove: boolean; cfi: string; excerpt: string; fraction: number }): Promise<void> {
    const result = remove ? await this.remove(this.annotations.filter(item => item.type === 'bookmark' && item.cfi === cfi).map(item => item.uuid))
      : await this.mark({ type: 'bookmark', cfi, text: excerpt, chapter: this.current.chapterTitle ?? '', color: DEFAULT_COLOR, position: fraction });
    this.set({ bookmarkError: result.ok ? null : result.code });
    // The page may already show the ribbon of a bookmark that was not saved.
    if (!result.ok) await this.sendMarks();
  }
  /** One write at a time; closing waits for them, so an accepted mark is never cut off. */
  private edit<T>(work: (writer: WriterToken) => Promise<Outcome<T>>): Promise<Outcome<T>> {
    const task = this.marking.then(async (): Promise<Outcome<T>> => {
      if (!this.writer) return { ok: false, code: 'READ_ONLY' };
      const result = await work(this.writer);
      if (result.ok) this.options.onMarked?.();
      return result;
    });
    this.marking = task.catch(() => {});
    return task;
  }

  // --- Saving -----------------------------------------------------------------------------

  private moved(location: { cfi: string; fraction: number }): void {
    this.unsaved = { cfi: location.cfi, fraction: location.fraction };
    if (!this.writer) { this.set({ save: 'readOnly' }); return; }
    if (this.current.save !== 'failed') this.set({ save: 'unsaved' });
    clearTimeout(this.timer);
    this.timer = window.setTimeout(() => { void this.flush(); }, SAVE_DELAY);
  }
  /** Writes the latest position now; false when it is still only in memory. */
  async flush(): Promise<boolean> {
    clearTimeout(this.timer);
    if (this.saving) await this.saving;
    if (!this.unsaved || !this.writer) return true;
    this.saving = this.write(this.unsaved, this.writer).finally(() => { this.saving = undefined; });
    return this.saving;
  }
  private async write(location: ReadingLocation, writer: WriterToken): Promise<boolean> {
    this.set({ save: 'saving' });
    const result = await this.options.facade.submitProgress(this.options.ws, writer, location);
    if (!result.ok) { this.set({ save: 'failed', saveError: result.code }); return false; }
    if (this.unsaved === location) { this.unsaved = null; this.set({ save: 'saved', saveError: null }); }
    else { this.set({ save: 'unsaved', saveError: null }); clearTimeout(this.timer); this.timer = window.setTimeout(() => { void this.flush(); }, SAVE_DELAY); }
    return true;
  }
  /** Asks again for the right to save, for example after the other tab was closed. */
  async takeWriter(): Promise<boolean> {
    if (this.writer) return true;
    const writer = await this.options.facade.acquireWriter(this.options.ws, this.options.book);
    if (this.abort.signal.aborted) { await writer?.release(); return false; }
    this.writer = writer;
    if (!writer) return false;
    this.set({ save: this.unsaved ? 'unsaved' : 'idle' });
    await this.flush();
    return true;
  }
  private async releaseWriter(): Promise<void> { const { writer } = this; this.writer = null; await writer?.release(); }

  /** Saves, then closes. False when the position could not be saved: the book then stays open. */
  async close(options: { discard?: boolean } = {}): Promise<boolean> {
    if (this.current.phase === 'closed') return true;
    if (options.discard) this.unsaved = null;
    await this.marking;
    if (!await this.flush()) return false;
    this.abort.abort(new DOMException('Reader closed', 'AbortError'));
    this.cancelSearch();
    this.set({ phase: 'closed' });
    // Everything is saved; removing the page releases all it holds without waiting for an answer.
    this.controller?.destroy();
    this.mapping?.destroy();
    await this.releaseWriter();
    return true;
  }
}
