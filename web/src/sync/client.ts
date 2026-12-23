// The one implementation of SyncFacade: storage plus the accounts connected in this tab.
import { ROOT, bookPath } from '@zen-read/sync-core/layout';
import type { AccountInput, AnnotationView, MarkChange, MarkDraft, Outcome, ReadingLocation, Snapshot, SyncFacade, SyncStatus, SyncSummary, WorkspaceView, WriterToken } from '../domain/contracts';
import { sha256 } from '../security/digest';
import { imageType } from '../security/image';
import { LIMITS } from '../security/limits';
import { normalizeAccountInput, type NormalizedAccount } from '../security/url';
import { acquireWriter, withLock, type LockManagerLike } from '../storage/locks';
import type { LibraryStorage } from '../storage/storage';
import { createDavTransport, type Transport } from './dav';
import { checkManifest, synchronize } from './engine';
import { SyncFailure, failureOf } from './failure';
import { RequestPolicy } from './policy';

export type ClientOptions = {
  storage: LibraryStorage; locks?: LockManagerLike; loopback?: boolean; clock?: () => number;
  /** Tells other tabs that a workspace changed. The message carries no content. */
  broadcast?: (ws: string) => void;
  createTransport?: typeof createDavTransport;
  /** Resolves when the bytes are an image a browser can decode at a sane size. */
  checkImage?: (image: Blob) => Promise<void>;
};
type Connection = { transport: Transport; abort: AbortController };
type Running<T> = { promise: Promise<Outcome<T>>; abort: AbortController };
const idle = (phase: SyncStatus['phase'], error: string | null = null, detail: string | null = null): SyncStatus => ({ phase, error, detail, done: 0, total: 0 });
const failed = (error: unknown): { ok: false; code: string; detail?: string } => { const { code, detail } = failureOf(error); return { ok: false, code, ...(detail ? { detail } : {}) }; };
const COVER_BYTES = 5 * 1024 * 1024, COVERS_PER_SYNC = 60, COVER_RETRY = 7 * 24 * 3600_000;

export class LibraryClient implements SyncFacade {
  private readonly connections = new Map<string, Connection>();
  private readonly statuses = new Map<string, SyncStatus>();
  private readonly listeners = new Map<string, Set<() => void>>();
  private readonly syncs = new Map<string, Promise<Outcome<SyncSummary>>>();
  private readonly downloads = new Map<string, Running<Blob>>();
  private readonly clock: () => number;
  readonly storage: LibraryStorage;
  constructor(private readonly options: ClientOptions) { this.storage = options.storage; this.clock = options.clock ?? Date.now; }

  // --- Accounts ---------------------------------------------------------------------------

  isConnected(ws: string): boolean { return this.connections.has(ws); }
  /**
   * Checks the address and password with one read, then remembers the address on this device
   * and the password in this tab's memory only. Writes nothing to the server.
   */
  async connect(input: AccountInput, signal?: AbortSignal): Promise<Outcome<WorkspaceView>> {
    const normalized = normalizeAccountInput({ ...input, folder: input.folder.trim().replace(/^\/+|\/+$/g, '') }, { loopback: this.options.loopback });
    if (!normalized.ok) return { ok: false, code: normalized.code };
    if (input.username.includes(':')) return { ok: false, code: 'INVALID_ACCOUNT' };
    if (!input.password) return { ok: false, code: 'PASSWORD_REQUIRED' };
    const abort = new AbortController();
    // The caller can cancel the attempt, not the connection that comes out of it.
    const cancel = (): void => abort.abort(new DOMException('Cancelled', 'AbortError'));
    signal?.addEventListener('abort', cancel, { once: true });
    try {
      const ws = await workspaceId(normalized.value);
      const transport = await this.transport(ws, normalized.value, input.password, abort.signal);
      if (!await checkManifest(transport)) return { ok: false, code: 'NO_DATA' };
      abort.signal.throwIfAborted();
      const id = await this.storage.accountWorkspace(normalized.value);
      this.disconnect(id);
      this.connections.set(id, { transport, abort });
      this.setStatus(id, idle('idle'));
      return { ok: true, value: (await this.storage.workspaces()).find(item => item.id === id)! };
    } catch (error) { return failed(error); } finally { signal?.removeEventListener('abort', cancel); }
  }
  /** Forgets the password and stops this account's requests. Everything stored here stays. */
  disconnect(ws: string): void {
    const connection = this.connections.get(ws);
    if (!connection) return;
    this.connections.delete(ws);
    connection.abort.abort(new DOMException('Account disconnected', 'AbortError'));
    this.setStatus(ws, idle('disconnected'));
  }
  async removeAccount(ws: string): Promise<Outcome<null>> {
    this.disconnect(ws);
    await this.syncs.get(ws);
    try { await this.storage.clearWorkspace(ws); this.changed(ws); return { ok: true, value: null }; } catch (error) { return failed(error); }
  }
  private async transport(ws: string, account: NormalizedAccount, password: string, signal: AbortSignal): Promise<Transport> {
    const state = await this.storage.policy(ws) ?? { ws, blockedUntil: 0, lastBusy: 0, failures: 0, moveSupported: null };
    const policy = new RequestPolicy(state, new URL(account.canonicalBaseURL).hostname, next => this.storage.savePolicy({ ...next }), this.clock);
    return (this.options.createTransport ?? createDavTransport)({ account, password, policy, signal });
  }

  // --- Facade -----------------------------------------------------------------------------

  async readSnapshot(ws: string): Promise<Outcome<Snapshot>> {
    try {
      const prefix = `${ws}/`, downloading = new Set([...this.downloads.keys()].filter(key => key.startsWith(prefix)).map(key => key.slice(prefix.length)));
      const snapshot = await this.storage.snapshot(ws, this.statuses.get(ws) ?? idle('disconnected'), downloading);
      return snapshot ? { ok: true, value: snapshot } : { ok: false, code: 'WORKSPACE_GONE' };
    } catch (error) { return failed(error); }
  }
  readAnnotations(ws: string, book?: string): Promise<AnnotationView[]> { return this.storage.annotations(ws, book); }

  /** One sync per account at a time, in this tab and, through a lock, in all others. */
  isSyncing(ws: string): boolean { return this.syncs.has(ws); }
  sync(ws: string, signal?: AbortSignal): Promise<Outcome<SyncSummary>> {
    const running = this.syncs.get(ws);
    if (running) return running;
    const task = this.runSync(ws, signal).finally(() => { this.syncs.delete(ws); });
    this.syncs.set(ws, task);
    return task;
  }
  private async runSync(ws: string, signal?: AbortSignal): Promise<Outcome<SyncSummary>> {
    const connection = this.connections.get(ws);
    if (!connection) return { ok: false, code: 'NOT_CONNECTED' };
    if (!this.options.locks) { this.setStatus(ws, idle('failed', 'NO_LOCKS')); return { ok: false, code: 'NO_LOCKS' }; }
    const abort = signal ? AbortSignal.any([connection.abort.signal, signal]) : connection.abort.signal;
    try {
      const result = await withLock(this.options.locks, `zenread:sync:${ws}`, () => synchronize({
        storage: this.storage, transport: connection.transport, ws, signal: abort, clock: this.clock,
        onPhase: (phase, done = 0, total = 0) => { if (!abort.aborted) this.setStatus(ws, { phase, error: null, detail: null, done, total }); },
      }));
      if (this.connections.get(ws) !== connection) return { ok: false, code: 'CANCELLED' };
      this.setStatus(ws, result?.value.cloudEmpty ? idle('failed', 'NO_DATA') : idle('idle'));
      // Another tab is doing it; its result arrives through the shared database.
      if (!result) return { ok: false, code: 'BUSY' };
      this.changed(ws);
      void this.fetchCovers(ws, connection).catch(() => {});
      return { ok: true, value: result.value };
    } catch (error) {
      const failure = failed(error);
      if (this.connections.get(ws) === connection) {
        // A refused password is never tried again; the interface asks for it instead.
        if (failure.code === 'UNAUTHORIZED') { this.disconnect(ws); this.setStatus(ws, idle('disconnected', failure.code)); }
        else this.setStatus(ws, failure.code === 'CANCELLED' ? idle('idle') : idle('failed', failure.code, failure.detail ?? null));
      }
      return failure;
    }
  }

  /** The book's file, from this device or verified from the cloud. */
  async download(ws: string, hash: string, signal?: AbortSignal): Promise<Outcome<Blob>> {
    try {
      const stored = await this.storage.blob(ws, hash, 'book');
      if (stored) return { ok: true, value: stored };
    } catch (error) { return failed(error); }
    const key = `${ws}/${hash}`, running = this.downloads.get(key);
    if (running) return running.promise;
    const connection = this.connections.get(ws);
    if (!connection) return { ok: false, code: 'NOT_CONNECTED' };
    const abort = new AbortController();
    const all = AbortSignal.any([connection.abort.signal, abort.signal, ...(signal ? [signal] : [])]);
    const promise = this.fetchBook(ws, hash, connection.transport, all).finally(() => { this.downloads.delete(key); this.changed(ws); });
    this.downloads.set(key, { promise, abort });
    this.changed(ws);
    return promise;
  }
  cancelDownload(ws: string, hash: string): void { this.downloads.get(`${ws}/${hash}`)?.abort.abort(new DOMException('Cancelled', 'AbortError')); }
  private async fetchBook(ws: string, hash: string, transport: Transport, signal: AbortSignal): Promise<Outcome<Blob>> {
    try {
      const bytes = await transport.read(bookPath(hash, 'epub').split('/'), LIMITS.fileBytes, () => {}, signal);
      // The app publishes the entry before the file, so this is "not yet", never "deleted".
      if (!bytes) { await this.storage.failDownload(ws, { hash, variant: 'book', state: 'missing', error: 'NOT_UPLOADED' }); return { ok: false, code: 'NOT_UPLOADED' }; }
      if (await sha256(bytes) !== hash) throw new SyncFailure('BOOK_CORRUPT');
      const blob = new Blob([bytes], { type: 'application/epub+zip' });
      await this.storage.putBlob(ws, { hash, variant: 'book', blob, digest: hash }, () => signal.throwIfAborted());
      return { ok: true, value: blob };
    } catch (error) {
      const failure = failed(error);
      if (failure.code !== 'CANCELLED' && failure.code !== 'BOOK_NOT_AVAILABLE') await this.storage.failDownload(ws, { hash, variant: 'book', state: 'failed', error: failure.code }).catch(() => {});
      return failure;
    }
  }
  /** Covers have no digest in the cloud: they are bounded, sniffed and decoded, not verified. */
  private async fetchCovers(ws: string, connection: Connection): Promise<void> {
    const snapshot = await this.readSnapshot(ws);
    if (!snapshot.ok) return;
    const tried = new Set((await this.storage.downloads(ws)).filter(item => item.variant === 'cover' && this.clock() - item.at < COVER_RETRY).map(item => item.hash));
    const wanted = snapshot.value.books.filter(book => !book.hasCover && !tried.has(book.hash));
    if (!wanted.length) return;
    const covers = [...ROOT.split('/'), 'covers'];
    const listed = new Set((await connection.transport.list(covers) ?? []).map(entry => entry.name));
    for (const { hash } of wanted.filter(book => listed.has(book.hash)).slice(0, COVERS_PER_SYNC)) {
      try {
        const bytes = await connection.transport.read([...covers, hash], COVER_BYTES);
        const type = bytes && imageType(new Uint8Array(bytes));
        if (!type) throw new SyncFailure('INVALID_COVER');
        const blob = new Blob([bytes], { type });
        await this.options.checkImage?.(blob);
        await this.storage.putBlob(ws, { hash, variant: 'cover', blob, digest: await sha256(bytes) }, () => connection.abort.signal.throwIfAborted());
        this.changed(ws);
      } catch (error) {
        const { code } = failureOf(error);
        if (code !== 'INVALID_COVER' && code !== 'TOO_LARGE') return;
        await this.storage.failDownload(ws, { hash, variant: 'cover', state: 'failed', error: code });
      }
    }
  }

  /** Null means read only: another tab holds the book, the browser has no locks, or this is a backup. */
  async acquireWriter(ws: string, book: string): Promise<WriterToken | null> { return (await this.storage.workspace(ws))?.type === 'backup' ? null : acquireWriter(this.options.locks, ws, book); }
  /** One edit outside the reader, with the same right to write that an open book needs. */
  async withWriter<T>(ws: string, book: string, work: (writer: WriterToken) => Promise<Outcome<T>>): Promise<Outcome<T>> {
    const writer = await this.acquireWriter(ws, book);
    if (!writer) return { ok: false, code: 'READ_ONLY' };
    try { return await work(writer); } finally { await writer.release(); }
  }
  submitProgress(ws: string, writer: WriterToken, location: ReadingLocation): Promise<Outcome<{ updatedAt: number }>> {
    return this.write(ws, writer, async () => ({ updatedAt: (await this.storage.writeProgress(ws, writer.book, location)).updatedAt }));
  }
  submitMark(ws: string, writer: WriterToken, draft: MarkDraft): Promise<Outcome<AnnotationView>> { return this.write(ws, writer, () => this.storage.writeMark(ws, writer.book, draft)); }
  changeMark(ws: string, writer: WriterToken, uuid: string, change: MarkChange): Promise<Outcome<AnnotationView>> { return this.write(ws, writer, () => this.storage.changeMark(ws, writer.book, uuid, change)); }
  removeMarks(ws: string, writer: WriterToken, uuids: string[]): Promise<Outcome<null>> { return this.write(ws, writer, async () => { await this.storage.removeMarks(ws, writer.book, uuids); return null; }); }
  private async write<T>(ws: string, writer: WriterToken, work: () => Promise<T>): Promise<Outcome<T>> {
    if (!writer.active || writer.ws !== ws) return { ok: false, code: 'READ_ONLY' };
    try { const value = await work(); this.changed(ws); return { ok: true, value }; } catch (error) { return failed(error); }
  }

  subscribe(ws: string, onRevision: () => void): () => void {
    const set = this.listeners.get(ws) ?? new Set();
    this.listeners.set(ws, set.add(onRevision));
    return () => { set.delete(onRevision); };
  }
  /** Called for changes made in other tabs. */
  refresh(ws: string): void { for (const listener of [...this.listeners.get(ws) ?? []]) listener(); }
  /** A change made here: this tab's views and the other tabs read the database again. */
  changed(ws: string): void { this.refresh(ws); this.options.broadcast?.(ws); }
  private setStatus(ws: string, status: SyncStatus): void { this.statuses.set(ws, status); this.refresh(ws); }
}

async function workspaceId(account: NormalizedAccount): Promise<string> { return `account:${await sha256(new TextEncoder().encode(account.identityTuple).buffer)}`; }
