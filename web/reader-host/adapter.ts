import { parse, walk, generate, url, ident, string } from './css-tree';
import {
  PROTOCOL_VERSION, parsePortMessage, parseWindowHandshake,
  type Context, type Request, type Reply, type ReaderEvent, type Location,
  type SafeStyle, type ReaderMark, type TocItem, type Rect,
} from '../src/reader/protocol';
import { isExpectedWindowEvent, parsePublicOrigins } from '../src/security/origins';
import { LIMITS } from '../src/security/limits';

type Build = { protocol: 1; buildId: string; appOrigin: string; readerOrigin: string };
declare const __WEB_BUILD__: Build;
export type ReaderHostState = 'idle' | 'handshaking' | 'opening' | 'restoring' | 'ready' | 'closing' | 'closed' | 'failed';
type SearchEvent = Extract<ReaderEvent, { kind: 'searchBatch' | 'searchProgress' }>;
export interface WebReader {
  openFile(file: File, options: { initialCfi: string | null; style: SafeStyle; signal: AbortSignal }): Promise<void>;
  turn(direction: -1 | 1, unit: 'page' | 'section'): unknown;
  gotoCfi(cfi: string): unknown;
  gotoHref(href: string): unknown;
  approximateGoto(fraction: number): unknown;
  setStyle(style: SafeStyle): unknown;
  replaceMarks(marks: ReaderMark[]): unknown;
  search(query: string, options: { requestId: string; signal: AbortSignal; onEvent: (event: SearchEvent) => void }): Promise<void>;
  clearSelection(): unknown;
  bookmarkHere(): { cfi: string; excerpt: string; fraction: number };
  getLocation(): Location | null;
  close(): unknown;
}
type EngineBridge = (name: string, data?: unknown) => Promise<unknown>;
export const cssAst = Object.freeze({
  parse, walk, generate,
  url: Object.freeze({ decode: url.decode }),
  ident: Object.freeze({ decode: ident.decode }),
  string: Object.freeze({ decode: string.decode }),
});

async function loadWebEngine(bridge: EngineBridge): Promise<WebReader> {
  // Static book import cannot work: selectWebHost must precede book's top-level
  // DOM/platform effects; these platform assets are supplied by the engine copy.
  const hostPath = '/engine/src/web-host.js';
  const bookPath = '/engine/src/book.js';
  const host = await import(/* @vite-ignore */ hostPath);
  host.selectWebHost({ bridge, cssAst });
  const book = await import(/* @vite-ignore */ bookPath);
  return book.createWebReader();
}

class HostError extends Error {
  constructor(readonly code: string, message: string) { super(message); }
}
const unsupported = (name: string) => ({ unsupported: true, code: 'UNSUPPORTED', event: name });
const unsupportedNotifications: Record<string, true> = {
  onCustomHighlightStatus: true, onReaderTextInteraction: true, onFootnoteClose: true,
  onTtsChapter: true, onTtsProgress: true, onPushState: true, onImageClick: true,
  onReaderWheelZoom: true, onQuickMarkError: true, onAutoScrollStopped: true,
  onImportError: true, onReaderStandby: true,
};
const mappedNotifications: Record<string, true> = {
  onLoadEnd: true, onMetadata: true, onSetToc: true, onSetProgressChapters: true,
  onRelocated: true, onReaderChapterState: true, onSelectionEnd: true,
  onSelectionCleared: true, onAnnotationClick: true, renderAnnotations: true,
  onWebBookmarkState: true, handleBookmark: true, onReaderTap: true, onClick: true,
  onReaderShortcut: true, onExternalLink: true, onReaderLoadError: true,
  onSearch: true, zenPageTurn: true, onPullUp: true,
};
const NORMAL_TIMEOUT = 10_000;
const OPEN_TIMEOUT = 30_000;
type Flight = {
  request: Request;
  controller: AbortController;
  timer: number | undefined;
  reject: (reason: HostError) => void;
  done: boolean;
};
type HostOptions = {
  window: Window;
  build: Build;
  loadEngine?: (bridge: EngineBridge) => Promise<WebReader>;
  onState?: (state: ReaderHostState, reason?: string) => void;
};

// The engine's pos is normalized to the R viewport; neither DPR nor A's frame
// offset belongs here. Annotation/selection CFIs remain ranges.
export function positionToRect(value: unknown, width: number, height: number): Rect {
  const pos = object(value);
  const left = number(pos.left), top = number(pos.top);
  const right = number(pos.right), bottom = number(pos.bottom);
  if ([left, top, right, bottom].some(v => v < 0 || v > 1) || right < left || bottom < top)
    throw new HostError('INVALID_ENGINE_EVENT', 'Invalid normalized position');
  return { x: left * width, y: top * height, width: (right - left) * width, height: (bottom - top) * height };
}
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value))
    throw new HostError('INVALID_ENGINE_EVENT', 'Expected engine event object');
  return value as Record<string, unknown>;
}
function number(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value))
    throw new HostError('INVALID_ENGINE_EVENT', 'Expected finite engine number');
  return value;
}
function text(value: unknown): string {
  if (typeof value !== 'string') throw new HostError('INVALID_ENGINE_EVENT', 'Expected engine text');
  return value;
}
/** Long passages are quoted in part; the marked range itself stays complete. */
const quote = (value: string): string => value.length > LIMITS.text ? `${value.slice(0, LIMITS.text - 1)}…` : value;
function tocItems(value: unknown, depth = 0, budget = { count: 0 }): TocItem[] {
  if (!Array.isArray(value) || depth > 16) throw new HostError('INVALID_ENGINE_EVENT', 'Invalid engine TOC');
  return value.map(entry => {
    if (++budget.count > LIMITS.toc) throw new HostError('INVALID_ENGINE_EVENT', 'TOC budget exceeded');
    const item = object(entry);
    // Grouping headings may have no link; an empty href marks them as not navigable.
    return { title: text(item.label), href: item.href == null ? '' : text(item.href), children: tocItems(item.subitems ?? [], depth + 1, budget) };
  });
}
function errorInfo(error: unknown): { code: string; message: string } {
  // Do not send arbitrary engine exception text (it can contain book contents).
  if (error instanceof HostError) return { code: error.code, message: error.message };
  if (error instanceof Error) {
    switch (error.message) {
      case 'INITIAL_CFI_UNAVAILABLE': return { code: 'INITIAL_CFI_UNAVAILABLE', message: 'The saved reading location is unavailable' };
      case 'INVALID_READING_LOCATION': return { code: 'INVALID_READING_LOCATION', message: 'The requested reading location is invalid' };
      case 'INVALID_SEARCH': return { code: 'INVALID_SEARCH', message: 'Search requires a non-empty supported query' };
      case 'INVALID_MARKS': return { code: 'INVALID_MARKS', message: 'Reader marks could not be applied' };
      case 'READER_NOT_READY': return { code: 'NOT_READY', message: 'Reader is not ready' };
    }
  }
  return { code: 'ENGINE_ERROR', message: 'Reader engine operation failed' };
}

export function createReaderHost(options: HostOptions) {
  const win = options.window;
  const build = options.build;
  const loadEngine = options.loadEngine ?? loadWebEngine;
  let state: ReaderHostState = 'idle';
  let context: Context | null = null;
  let port: MessagePort | null = null;
  let engine: WebReader | null = null;
  let enginePromise: Promise<WebReader> | null = null;
  let engineCleanup: Promise<void> | null = null;
  let eventId = 0;
  let bound = false;
  let handshakeTimer: number | undefined;
  let opening: Flight | null = null;
  let search: Flight | null = null;
  let ordinary: Flight | null = null;
  let loadDirection: 'ltr' | 'rtl' | null = null;
  const seen = new Set<string>();
  const replied = new Set<string>();
  const flights = new Map<string, Flight>();

  function setState(next: ReaderHostState, reason?: string) {
    state = next;
    options.onState?.(state, reason);
  }
  function active() { return state !== 'closed' && state !== 'failed'; }
  function acceptsEngineEvents() { return active() && state !== 'closing'; }
  function send(value: unknown) {
    const parsed = parsePortMessage(value);
    if (!parsed.ok) throw new HostError('INVALID_OUTBOUND', 'Reader output failed protocol validation');
    if (!port) throw new HostError('NOT_BOUND', 'Reader port is not bound');
    port.postMessage(parsed.value);
  }
  function event(payload: ReaderEvent, requestId: string | null = null) {
    if (!context || !active()) return;
    const next = eventId + 1;
    send({ ...context, type: 'event', eventId: next, requestId, payload });
    eventId = next;
  }
  function reply(requestId: string, body: { status: 'accepted' } | { status: 'completed'; location?: Location } | { status: 'rejected'; code: string; message: string }) {
    if (!context || replied.has(requestId) || !active()) return;
    const message: Reply = { ...context, type: 'reply', requestId, ...body };
    send(message);
    replied.add(requestId);
  }
  function reject(requestId: string, error: unknown) {
    reply(requestId, { status: 'rejected', ...errorInfo(error) });
  }
  function finish(flight: Flight) {
    flight.done = true;
    clearTimeout(flight.timer);
    flights.delete(flight.request.requestId);
    if (ordinary === flight) ordinary = null;
    if (opening === flight) opening = null;
    if (search === flight) search = null;
  }
  function interrupt(flight: Flight, reason: HostError) {
    if (flight.done) return;
    flight.controller.abort(reason);
    flight.reject(reason);
  }
  function cancelSearch(reason = new HostError('CANCELLED', 'Search cancelled')) {
    if (!search || search.done) return;
    const previous = search;
    interrupt(previous, reason);
    // End immediately, then ignore even an engine that resolves/produces late.
    finish(previous);
    event({ kind: 'searchEnd', cancelled: true }, previous.request.requestId);
  }
  function release() {
    clearTimeout(handshakeTimer);
    handshakeTimer = undefined;
    win.removeEventListener('message', onWindowMessage);
    win.removeEventListener('pagehide', onPageHide);
    if (port) {
      port.onmessage = null;
      port.onmessageerror = null;
      port.close();
      port = null;
    }
  }
  function fail(error: unknown) {
    if (!active()) return;
    const info = errorInfo(error);
    try { event({ kind: 'error', ...info }); } catch { /* Broken port: teardown still runs. */ }
    for (const flight of flights.values()) interrupt(flight, new HostError(info.code, info.message));
    setState('failed', info.code);
    release();
    // Abort before cleanup; pending static imports are also closed once loaded.
    if (enginePromise) void closeEngine().catch(() => {});
  }
  function onPageHide() { destroy(); }
  function destroy() {
    if (!active()) return;
    for (const flight of flights.values()) interrupt(flight, new HostError('CANCELLED', 'Reader destroyed'));
    setState('closed');
    release();
    if (enginePromise) void closeEngine().catch(() => {});
  }
  function closeEngine(): Promise<void> {
    engineCleanup ??= Promise.resolve().then(async () => {
      const loaded = engine ?? await enginePromise;
      await loaded?.close();
    });
    return engineCleanup;
  }
  async function getEngine(): Promise<WebReader> {
    enginePromise ??= loadEngine(bridge);
    const loaded = await enginePromise;
    if (!active() || state === 'closing') {
      void closeEngine().catch(() => {});
      throw new HostError('CANCELLED', 'Reader closed during engine import');
    }
    engine = loaded;
    return loaded;
  }

  // Bridge calls are a closed table, never RPC method dispatch. Known fire-and-
  // forget notifications settle even when unsupported, avoiding unhandled rejects.
  async function bridge(name: string, value?: unknown): Promise<unknown> {
    if (name === 'onPdfReadingSettings') return null;
    if (Object.hasOwn(unsupportedNotifications, name)) return unsupported(name);
    if (!Object.hasOwn(mappedNotifications, name))
      throw new HostError('UNSUPPORTED', `Unsupported reader query: ${name.slice(0, 128)}`);
    if (!acceptsEngineEvents()) return unsupported(name);
    const requestId = opening?.request.requestId ?? ordinary?.request.requestId ?? null;
    try {
      switch (name) {
        case 'onLoadEnd': {
          const data = object(value);
          if (data.dir !== 'ltr' && data.dir !== 'rtl') throw new HostError('INVALID_ENGINE_EVENT', 'Invalid reading direction');
          if (opening) loadDirection = data.dir;
          else throw new HostError('INVALID_ENGINE_EVENT', 'Unexpected load completion');
          return null;
        }
        case 'onMetadata': {
          const data = object(value);
          const payload: ReaderEvent = { kind: 'metadata', title: text(data.title), author: text(data.author) };
          if (data.cover !== undefined) {
            if (!(data.cover instanceof Blob)) throw new HostError('INVALID_ENGINE_EVENT', 'Invalid metadata cover');
            payload.cover = data.cover;
          }
          event(payload, requestId);
          return null;
        }
        case 'onSetToc': event({ kind: 'toc', items: tocItems(value) }, requestId); return null;
        case 'onSetProgressChapters': {
          if (!Array.isArray(value)) throw new HostError('INVALID_ENGINE_EVENT', 'Invalid progress chapters');
          event({ kind: 'progressChapters', fractions: value.map(item => number(object(item).start)) }, requestId);
          return null;
        }
        case 'onRelocated': {
          const data = object(value);
          // Synchronously snapshot the engine's collapsed location before any
          // subsequent relocation or completion can change it or sync state.
          const location = engine?.getLocation();
          const readingAction = state === 'ready' && data.readingAction === true &&
            (!ordinary || ordinary.request.payload.kind === 'turn');
          if (!location) throw new HostError('INVALID_ENGINE_EVENT', 'Missing reader location');
          event({ kind: 'relocated', location, chapterHref: data.chapterHref == null ? null : text(data.chapterHref), readingAction }, requestId);
          event({ kind: 'chapterState', section: number(data.currentChapter), sections: number(data.totalChapters), page: number(data.chapterCurrentPage), pages: number(data.chapterTotalPages) }, requestId);
          return null;
        }
        case 'onReaderChapterState': {
          const data = object(value);
          if (data.state === 'failed') event({ kind: 'error', code: 'CHAPTER_LOAD_FAILED', message: 'Reader chapter load failed' }, requestId);
          // loading/ready/timing have no frozen protocol equivalent; actual
          // section/page counters are emitted with onRelocated above.
          return unsupported(name);
        }
        case 'onSelectionEnd': {
          const data = object(value);
          if (data.footnote === true) return unsupported('footnoteSelection');
          if (!Array.isArray(data.annotationIds)) throw new HostError('INVALID_ENGINE_EVENT', 'Missing selection annotation IDs');
          if (!text(data.text).trim()) return null;
          event({ kind: 'selection', cfi: text(data.cfi), text: quote(text(data.text)), rect: positionToRect(data.pos, win.innerWidth, win.innerHeight), annotationIds: data.annotationIds.map(number) });
          return null;
        }
        case 'onSelectionCleared': event({ kind: 'selectionCleared' }); return null;
        case 'onAnnotationClick': {
          const data = object(value), annotation = object(data.annotation);
          event({ kind: 'annotationClick', id: number(annotation.id), cfi: text(annotation.value), rect: positionToRect(data.pos, win.innerWidth, win.innerHeight) });
          return null;
        }
        case 'renderAnnotations': event({ kind: 'annotationsWanted' }, requestId); return null;
        case 'onWebBookmarkState': {
          const data = object(value);
          event({ kind: 'bookmarkState', cfi: data.cfi === null ? null : text(data.cfi) });
          return null;
        }
        case 'handleBookmark': {
          // The pull-down gesture. The engine already changed its ribbon; A stores the bookmark
          // or, when it cannot, sends the marks again to put the ribbon right.
          const data = object(value), detail = object(data.detail);
          if (typeof detail.cfi !== 'string') return unsupported(name);
          event({ kind: 'bookmarkRequest', remove: data.remove === true, cfi: detail.cfi, excerpt: typeof detail.content === 'string' ? quote(detail.content) : '', fraction: Math.max(0, Math.min(1, number(detail.percentage))) });
          return null;
        }
        case 'onReaderTap': case 'onClick': {
          const data = object(value), x = number(data.x), y = number(data.y);
          if (x < 0 || x > 1 || y < 0 || y > 1) throw new HostError('INVALID_ENGINE_EVENT', 'Invalid normalized tap');
          event({ kind: 'tap', x: x * win.innerWidth, y: y * win.innerHeight });
          // book.js only falls through to onClick when onReaderTap is not true.
          return true;
        }
        case 'onPullUp': event({ kind: 'shortcut', action: 'closePanel' }); return null;
        case 'onReaderShortcut': {
          if (value !== 'toc' && value !== 'search' && value !== 'style' && value !== 'closePanel') return unsupported(name);
          event({ kind: 'shortcut', action: value });
          return null;
        }
        case 'onExternalLink': {
          const href = typeof value === 'string' ? value : text(object(value).href);
          event({ kind: 'externalLink', href });
          return null;
        }
        case 'onReaderLoadError': event({ kind: 'error', code: 'OPEN_FAILED', message: 'Reader could not open the EPUB' }, requestId); return null;
        case 'onSearch': return unsupported(name); // Web search uses its per-request onEvent closure only.
        case 'zenPageTurn': return unsupported(name); // Web uses the engine's direct page input, not a native animation RPC.
        default: throw new HostError('UNSUPPORTED', `Unsupported reader query: ${name.slice(0, 128)}`);
      }
    } catch (error) {
      if (error instanceof HostError && error.code === 'UNSUPPORTED') throw error;
      const info = errorInfo(error);
      // Invalid known notifications must not reject an ignored engine promise.
      try { event({ kind: 'error', ...info }, requestId); } catch { fail(error); }
      return { unsupported: true, event: name, ...info };
    }
  }

  async function run(request: Request, timeout: number, operation: (flight: Flight) => Promise<void>, mode: 'open' | 'search' | 'ordinary') {
    let rejectAbort!: (reason: HostError) => void;
    // ES2022 is the project's browser target; Promise.withResolvers is ES2024.
    const interrupted = new Promise<never>((_, rejectPromise) => { rejectAbort = rejectPromise; });
    const flight: Flight = { request, controller: new AbortController(), timer: undefined, reject: rejectAbort, done: false };
    flights.set(request.requestId, flight);
    if (mode === 'open') opening = flight;
    else if (mode === 'search') search = flight;
    else ordinary = flight;
    arm(flight, timeout);
    try {
      await Promise.race([operation(flight), interrupted]);
      if (flight.done || !active()) return false;
      if (mode === 'search') event({ kind: 'searchEnd', cancelled: false }, request.requestId);
      else if (mode === 'open') {
        if (loadDirection === null) throw new HostError('OPEN_FAILED', 'Engine did not report load completion');
        setState('restoring');
        event({ kind: 'loadEnd', direction: loadDirection }, request.requestId);
        setState('ready');
      } else reply(request.requestId, { status: 'completed' });
      return true;
    } catch (error) {
      if (flight.done || !active()) return false;
      const info = errorInfo(error);
      if (replied.has(request.requestId)) {
        event({ kind: 'error', ...info }, request.requestId);
        if (mode === 'search') event({ kind: 'searchEnd', cancelled: true }, request.requestId);
      } else reject(request.requestId, error);
      // An unsignalled engine operation cannot safely be reused after timeout.
      if ((mode === 'open' && state !== 'closing') || (info.code === 'TIMEOUT' && mode === 'ordinary')) fail(error);
      return false;
    } finally { finish(flight); }
  }
  function arm(flight: Flight, timeout: number) {
    clearTimeout(flight.timer);
    flight.timer = win.setTimeout(() => interrupt(flight, new HostError('TIMEOUT', 'Reader operation timed out')), timeout);
  }
  function requireReady(request: Request) {
    if (state !== 'ready' && state !== 'restoring') {
      reject(request.requestId, new HostError('NOT_READY', 'Reader is not ready'));
      return false;
    }
    return true;
  }
  function dispatch(request: Request) {
    const command = request.payload;
    if (command.kind === 'close') {
      void close(request).catch(fail);
      return;
    }
    if (state === 'closing') { reject(request.requestId, new HostError('CLOSING', 'Reader is closing')); return; }
    if (command.kind === 'cancel') {
      const target = flights.get(command.targetRequestId);
      if (target === search && target) cancelSearch();
      else if (target === opening && target) interrupt(target, new HostError('CANCELLED', 'Reader operation cancelled'));
      else if (target) {
        reject(request.requestId, new HostError('UNSUPPORTED', 'This engine operation cannot be cancelled independently'));
        return;
      }
      reply(request.requestId, { status: 'completed' });
      return;
    }
    if (command.kind === 'openFile') {
      if (state !== 'handshaking' || enginePromise) { reject(request.requestId, new HostError('ALREADY_OPEN', 'A reader session opens only one book')); return; }
      setState('opening');
      reply(request.requestId, { status: 'accepted' });
      void run(request, OPEN_TIMEOUT, async flight => {
        const reader = await getEngine();
        if (flight.controller.signal.aborted) throw new HostError('CANCELLED', 'Open cancelled');
        await reader.openFile(command.file, { initialCfi: command.initialCfi, style: command.style, signal: flight.controller.signal });
      }, 'open').catch(fail);
      return;
    }
    if (!requireReady(request)) return;
    if (command.kind === 'search') {
      cancelSearch();
      reply(request.requestId, { status: 'accepted' });
      void run(request, NORMAL_TIMEOUT, async flight => {
        let progress = -1;
        await engine!.search(command.query, {
          requestId: request.requestId, signal: flight.controller.signal,
          onEvent(payload) {
            if (flight.done || flight.controller.signal.aborted || search !== flight || !active()) return;
            if (payload.kind !== 'searchBatch' && payload.kind !== 'searchProgress') throw new HostError('INVALID_ENGINE_EVENT', 'Invalid search event');
            event(payload, request.requestId);
            if (payload.kind === 'searchBatch') {
              if (payload.hits.length > 0) arm(flight, NORMAL_TIMEOUT);
            } else if (payload.fraction > progress) {
              progress = payload.fraction;
              arm(flight, NORMAL_TIMEOUT);
            }
          },
        });
      }, 'search').catch(fail);
      return;
    }
    if (ordinary) { reject(request.requestId, new HostError('BUSY', 'Another reader command is in flight')); return; }
    void run(request, NORMAL_TIMEOUT, async flight => {
      const reader = engine!;
      // No indexing into engine with user-supplied names.
      switch (command.kind) {
        case 'turn': await reader.turn(command.direction, command.unit); break;
        case 'gotoCfi': await reader.gotoCfi(command.cfi); break;
        case 'gotoHref': await reader.gotoHref(command.href); break;
        case 'approximateGoto': await reader.approximateGoto(command.fraction); break;
        case 'style': await reader.setStyle(command.value); break;
        case 'marks': await reader.replaceMarks(command.value); break;
        case 'clearSelection': await reader.clearSelection(); break;
        case 'bookmarkHere': {
          const page = reader.bookmarkHere();
          reply(request.requestId, { status: 'accepted' });
          event({ kind: 'bookmarkRequest', remove: false, ...page, excerpt: quote(page.excerpt) }, request.requestId);
          break;
        }
        case 'getLocation': {
          const location = await reader.getLocation();
          if (flight.done || flight.controller.signal.aborted) return;
          if (!location) throw new HostError('NOT_READY', 'Reader has no location');
          reply(request.requestId, { status: 'completed', location });
          break;
        }
        default: throw new HostError('UNSUPPORTED', 'Unsupported reader command');
      }
    }, 'ordinary').catch(fail);
  }
  async function close(request: Request) {
    if (state === 'closing') { reject(request.requestId, new HostError('CLOSING', 'Reader is closing')); return; }
    setState('closing');
    cancelSearch();
    for (const flight of flights.values()) interrupt(flight, new HostError('CANCELLED', 'Reader closing'));
    const completed = await run(request, NORMAL_TIMEOUT, async () => { await closeEngine(); }, 'ordinary');
    if (!active()) return;
    if (!completed) { fail(new HostError('CLOSE_FAILED', 'Reader could not release its resources')); return; }
    event({ kind: 'closed' }, request.requestId);
    setState('closed');
    // postMessage is queued before the endpoint is released.
    setTimeout(release, 0);
  }

  function onPortMessage(event: MessageEvent<unknown>) {
    if (!context || !active()) return;
    const parsed = parsePortMessage(event.data);
    if (!parsed.ok) {
      // A malformed/unknown payload may still have a valid command envelope.
      // Read data descriptors, never invoke arbitrary accessors in parser tests.
      if (!event.data || typeof event.data !== 'object' || Array.isArray(event.data)) return;
      const descriptors = Object.getOwnPropertyDescriptors(event.data);
      if (Object.values(descriptors).some(d => !('value' in d))) return;
      const candidate = Object.fromEntries(Object.entries(descriptors).map(([key, descriptor]) => [key, descriptor.value]));
      if (candidate.type !== 'command') return;
      const envelope = parsePortMessage({ ...candidate, payload: { kind: 'clearSelection' } });
      if (!envelope.ok || envelope.value.type !== 'command') return;
      const rejected = envelope.value;
      if (rejected.session !== context.session || rejected.generation !== context.generation || seen.has(rejected.requestId)) return;
      if (seen.size >= LIMITS.maxSessionRequests) {
        fail(new HostError('SESSION_LIMIT', 'Reader session request budget exhausted; reopen the reader'));
        return;
      }
      seen.add(rejected.requestId);
      reject(rejected.requestId, new HostError('INVALID_COMMAND', 'Unknown or invalid reader command'));
      return;
    }
    const request = parsed.value;
    if (request.type !== 'command' || request.session !== context.session || request.generation !== context.generation || seen.has(request.requestId)) return;
    if (seen.size >= LIMITS.maxSessionRequests) {
      fail(new HostError('SESSION_LIMIT', 'Reader session request budget exhausted; reopen the reader'));
      return;
    }
    seen.add(request.requestId);
    try { dispatch(request); } catch (error) { fail(error); }
  }
  function onWindowMessage(event: MessageEvent<unknown>) {
    if (!isExpectedWindowEvent(event, build.appOrigin, win.parent)) return;
    const parsed = parseWindowHandshake(event.data);
    if (!parsed.ok || parsed.value.type !== 'reader-init') return;
    if (parsed.value.buildId !== build.buildId || parsed.value.protocol !== build.protocol) {
      for (const transferred of event.ports) transferred.close();
      fail(new HostError('VERSION_MISMATCH', 'Reader and application builds do not match'));
      return;
    }
    if (bound || state !== 'handshaking' || event.ports.length !== 1) {
      for (const transferred of event.ports) transferred.close();
      return;
    }
    const transferred = event.ports[0];
    bound = true;
    context = { protocol: PROTOCOL_VERSION, session: parsed.value.session, generation: parsed.value.generation };
    port = transferred;
    port.onmessage = onPortMessage;
    port.onmessageerror = () => fail(new HostError('MESSAGE_ERROR', 'Reader message could not be decoded'));
    port.start();
    clearTimeout(handshakeTimer);
    handshakeTimer = undefined;
    try { send({ ...context, type: 'bound', buildId: build.buildId }); } catch (error) { fail(error); }
  }
  function start() {
    if (state !== 'idle') return;
    const origins = parsePublicOrigins({ mode: build.appOrigin === 'http://localhost:4173' ? 'development' : 'production', appOrigin: build.appOrigin, readerOrigin: build.readerOrigin });
    const ready = parseWindowHandshake({ type: 'reader-ready', protocol: build.protocol, buildId: build.buildId });
    if (!origins.ok || !ready.ok || win.location.origin !== build.readerOrigin || win.parent === win) {
      fail(new HostError('INVALID_HOST', 'Reader requires its configured cross-origin application parent'));
      return;
    }
    setState('handshaking');
    win.addEventListener('message', onWindowMessage);
    win.addEventListener('pagehide', onPageHide);
    handshakeTimer = win.setTimeout(() => fail(new HostError('HANDSHAKE_TIMEOUT', 'Reader handshake timed out')), NORMAL_TIMEOUT);
    win.parent.postMessage(ready.value, build.appOrigin);
  }
  return { start, destroy, getState: () => state };
}
export interface ReaderAdapterOptions {
  window: Window;
  build: Build;
  bootPreparation?: () => void | Promise<void>;
  createHost?: typeof createReaderHost;
}

export function startReaderHost(options: ReaderAdapterOptions) {
  const win = options.window;
  if (win.parent === win) {
    const bootPreparation = options.bootPreparation ?? (() => import('./offline-register').then(module => module.bootReaderPreparation()));
    void Promise.resolve().then(bootPreparation).catch(() => {
      const status = win.document.getElementById('reader-status');
      if (status) status.textContent = '离线阅读准备失败';
    });
    return null;
  }
  const host = (options.createHost ?? createReaderHost)({
    window: win,
    build: options.build,
    onState(state, reason) {
      const status = win.document.getElementById('reader-status');
      if (status) status.textContent = state === 'failed' ? `阅读画布不可用（${reason ?? 'UNKNOWN'}）` : '';
    },
  });
  host.start();
  return host;
}

// Importing the module in a unit test does not fabricate a build or bind a port.
if (typeof __WEB_BUILD__ !== 'undefined' && typeof window !== 'undefined') {
  startReaderHost({ window, build: __WEB_BUILD__ });
}

