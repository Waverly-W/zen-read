// The only code that writes the library. Every method is one short transaction without network
// waits: records, what the interface sees and the pending queue change together or not at all.
import { compare, merge } from '@zen-read/sync-core/merge';
import { RecordKind, canonical, progressRecord, recordKey } from '@zen-read/sync-core/record';
import type { AnnotationView, Availability, BookView, ReadingLocation, Snapshot, SyncStatus, WorkspaceView } from '../domain/contracts';
import { bookRow, isHidden, openable, project, type SyncRecord } from '../domain/projection';
import type { NormalizedAccount } from '../security/url';
import type { BlobRow, BlobVariant, DownloadRow, PendingRow, PolicyRow, RecordRow, WorkspaceRow, ZenDatabase } from './schema';

export type RemoteSnapshot = { records: Map<string, SyncRecord>; segments: string[] };
export type StorageOptions = { clock?: () => number; uuid?: () => string; notify?: (ws: string) => void };
const GLOBAL = 'global';
const row = (ws: string, record: SyncRecord): RecordRow => ({ ws, kind: record.kind, id: record.id, record });
const toMap = (rows: RecordRow[]): Map<string, SyncRecord> => merge(rows.map(item => item.record)) as Map<string, SyncRecord>;
const newer = (a: SyncRecord | undefined, b: SyncRecord | undefined): SyncRecord | undefined => !a ? b : !b ? a : compare(a, b) >= 0 ? a : b;

export class LibraryStorage {
  private readonly clock: () => number;
  private readonly uuid: () => string;
  private readonly notify: (ws: string) => void;
  constructor(readonly db: ZenDatabase, options: StorageOptions = {}) {
    this.clock = options.clock ?? Date.now;
    this.uuid = options.uuid ?? (() => crypto.randomUUID());
    this.notify = options.notify ?? (() => {});
  }

  // --- Workspaces -------------------------------------------------------------------------

  async localWorkspace(): Promise<string> {
    const { db } = this;
    return db.transaction('rw', db.workspaces, async () => {
      const existing = await db.workspaces.where('type').equals('local').first();
      if (existing) return existing.id;
      const id = `local:${this.uuid()}`;
      await db.workspaces.add({ id, type: 'local', identityVersion: 1, identityTuple: id, baseURL: '', folder: '', username: '', device: this.uuid(), revision: 0, createdAt: this.clock() });
      return id;
    });
  }
  async accountWorkspace(account: NormalizedAccount): Promise<string> {
    const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(account.identityTuple));
    const id = `account:${[...new Uint8Array(digest)].map(byte => byte.toString(16).padStart(2, '0')).join('')}`;
    const { db } = this;
    await db.transaction('rw', db.workspaces, async () => {
      if (await db.workspaces.get(id)) return;
      const folder = account.canonicalFolder.split('/').map(decodeURIComponent).join('/');
      await db.workspaces.add({ id, type: 'account', identityVersion: 1, identityTuple: account.identityTuple, baseURL: account.canonicalBaseURL, folder, username: account.username, device: this.uuid(), revision: 0, createdAt: this.clock() });
    });
    return id;
  }
  async workspaces(): Promise<WorkspaceView[]> {
    const rows = await this.db.workspaces.toArray();
    const views = rows.sort((a, b) => Number(a.type === 'account') - Number(b.type === 'account') || a.createdAt - b.createdAt).map(view);
    // The host and folder name an account; the user name is added only where that is not enough.
    return views.map(item => views.some(other => other !== item && other.label === item.label) ? { ...item, label: `${item.label} (${item.username})` } : item);
  }
  async workspace(ws: string): Promise<WorkspaceRow | undefined> { return this.db.workspaces.get(ws); }

  /** Deletes everything of one workspace from this device. Nothing remote, no other workspace. */
  async clearWorkspace(ws: string): Promise<void> {
    const { db } = this;
    await db.transaction('rw', db.tables, async () => {
      await Promise.all([db.workspaces.delete(ws), db.syncHeads.delete(ws), db.policy.delete(ws)]);
      for (const table of [db.mirrorRecords, db.localRecords, db.pending, db.segments, db.books, db.annotations, db.blobs, db.downloads, db.settings]) await table.where('ws').equals(ws).delete();
    });
    this.notify(ws);
  }

  // --- Reading ----------------------------------------------------------------------------

  async snapshot(ws: string, sync: SyncStatus, downloading: ReadonlySet<string>): Promise<Snapshot | null> {
    const { db } = this;
    return db.transaction('r', [db.workspaces, db.books, db.blobs, db.downloads, db.pending, db.syncHeads], async () => {
      const workspace = await db.workspaces.get(ws);
      if (!workspace) return null;
      const [rows, blobs, downloads, pending, head] = await Promise.all([
        db.books.where('ws').equals(ws).toArray(), db.blobs.where('ws').equals(ws).primaryKeys(), db.downloads.where('ws').equals(ws).toArray(),
        db.pending.where('ws').equals(ws).primaryKeys(), db.syncHeads.get(ws),
      ]);
      const shown = new Set(rows.map(book => book.hash)), stored = new Set(blobs.map(([, hash, variant]) => `${variant}/${hash}`));
      const failures = new Map(downloads.filter(item => item.variant === 'book').map(item => [item.hash, item]));
      const books = rows.map((book): BookView => {
        const failure = failures.get(book.hash);
        const availability: Availability = !openable(book.format) ? 'unsupported' : stored.has(`book/${book.hash}`) ? 'ready'
          : downloading.has(book.hash) ? 'downloading' : failure?.state ?? 'remote';
        return {
          hash: book.hash, title: book.title, author: book.author, format: book.format, group: book.group, createdAt: book.createdAt,
          location: book.location, progress: book.progress, readAt: book.readAt, availability,
          downloadError: availability === 'failed' ? failure!.error : null, hasCover: stored.has(`cover/${book.hash}`),
        };
      });
      books.sort((a, b) => (b.readAt ?? 0) - (a.readAt ?? 0) || b.createdAt - a.createdAt || (a.hash < b.hash ? -1 : 1));
      return {
        workspace: view(workspace), revision: workspace.revision, books, policyReady: workspace.type === 'local' || head?.complete === true,
        // Rows of books that became private wait silently; a count would say that they exist.
        pending: new Set(pending.map(([, kind, id]) => `${kind}/${id}`).filter(key => shown.has(key.slice(key.indexOf('/') + 1)))).size,
        snapshotAt: head?.snapshotAt ?? null, cloudConfirmedAt: head?.cloudConfirmedAt ?? null, sync,
      };
    });
  }
  async annotations(ws: string, book?: string): Promise<AnnotationView[]> {
    const rows = await (book === undefined ? this.db.annotations.where('ws').equals(ws) : this.db.annotations.where('[ws+book]').equals([ws, book])).toArray();
    return rows.sort((a, b) => a.position - b.position || a.createdAt - b.createdAt).map(({ ws: _ws, ...annotation }) => annotation);
  }
  /** The stored file, only for books the interface may show. */
  async blob(ws: string, hash: string, variant: BlobVariant): Promise<Blob | null> {
    const { db } = this;
    return db.transaction('r', db.books, db.blobs, async () => await db.books.get([ws, hash]) ? (await db.blobs.get([ws, hash, variant]))?.blob ?? null : null);
  }

  // --- Local books ------------------------------------------------------------------------

  /** Adds a file to the local workspace; false when it is already there. */
  async importLocal(ws: string, book: { hash: string; file: Blob; title: string; author: string; cover: Blob | null; location?: ReadingLocation }): Promise<boolean> {
    const { db } = this;
    const added = await db.transaction('rw', [db.workspaces, db.localRecords, db.books, db.blobs], async () => {
      const workspace = await db.workspaces.get(ws);
      if (workspace?.type !== 'local') throw new Error('NOT_LOCAL_WORKSPACE');
      if (await db.books.get([ws, book.hash])) return false;
      const now = this.clock(), base = { updatedAt: now, device: workspace.device, deleted: false };
      const records: SyncRecord[] = [{ kind: RecordKind.BOOK, id: book.hash, ...base, data: { title: book.title, author: book.author, format: 'EPUB', createdAt: now } }];
      if (book.location) records.push(progressRecord({ book: book.hash, location: book.location.cfi, progress: book.location.fraction, updatedAt: now, device: workspace.device }) as SyncRecord);
      await db.localRecords.bulkPut(records.map(record => row(ws, record)));
      await db.blobs.put({ ws, hash: book.hash, variant: 'book', blob: book.file, digest: book.hash, storedAt: now });
      if (book.cover) await db.blobs.put({ ws, hash: book.hash, variant: 'cover', blob: book.cover, digest: '', storedAt: now });
      await db.books.put({ ws, ...bookRow(toMap(records.map(record => row(ws, record))), book.hash)! });
      await this.touch(ws);
      return true;
    });
    if (added) this.notify(ws);
    return added;
  }
  async removeLocal(ws: string, hash: string): Promise<void> {
    const { db } = this;
    await db.transaction('rw', [db.workspaces, db.localRecords, db.books, db.blobs], async () => {
      if ((await db.workspaces.get(ws))?.type !== 'local') throw new Error('NOT_LOCAL_WORKSPACE');
      await db.localRecords.bulkDelete([RecordKind.BOOK, RecordKind.PROGRESS].map(kind => [ws, kind, hash] as [string, string, string]));
      await db.books.delete([ws, hash]);
      await db.blobs.bulkDelete([[ws, hash, 'book'], [ws, hash, 'cover']]);
      await this.touch(ws);
    });
    this.notify(ws);
  }

  // --- Editing ----------------------------------------------------------------------------

  /**
   * Records a reading position. Its clock always passes the version known here, so going back
   * in a book also wins. Accounts queue a new immutable version; local books have no queue.
   */
  async writeProgress(ws: string, book: string, location: ReadingLocation): Promise<SyncRecord> {
    const { db } = this;
    const record = await db.transaction('rw', [db.workspaces, db.mirrorRecords, db.localRecords, db.pending, db.books], async () => {
      const [workspace, shown] = await Promise.all([db.workspaces.get(ws), db.books.get([ws, book])]);
      if (!workspace || !shown) throw new Error('BOOK_NOT_AVAILABLE');
      const key: [string, string, string] = [ws, RecordKind.PROGRESS, book];
      const known = newer((await db.mirrorRecords.get(key))?.record, (await db.localRecords.get(key))?.record);
      const next = progressRecord({ book, location: location.cfi, progress: location.fraction, updatedAt: Math.max(this.clock(), (known?.updatedAt ?? 0) + 1), device: workspace.device }) as SyncRecord;
      await db.localRecords.put(row(ws, next));
      if (workspace.type === 'account') await db.pending.add({ ...row(ws, next), versionId: this.uuid(), createdAt: this.clock() });
      await db.books.put({ ...shown, location: location.cfi, progress: next.data!.progress as number, readAt: next.updatedAt });
      await this.touch(ws);
      return next;
    });
    this.notify(ws);
    return record;
  }

  // --- Sync -------------------------------------------------------------------------------

  async head(ws: string) { return this.db.syncHeads.get(ws); }
  /** The versions waiting now. Later edits get their own versions and are not in this set. */
  async capturePending(ws: string): Promise<PendingRow[]> { return this.db.pending.where('ws').equals(ws).toArray(); }
  async segment(ws: string, digest: string): Promise<ArrayBuffer | null> { return (await this.db.segments.get([ws, digest]))?.bytes ?? null; }
  async putSegment(ws: string, digest: string, bytes: ArrayBuffer): Promise<void> { await this.db.segments.put({ ws, digest, bytes }); }

  /**
   * Replaces the mirror with a complete, verified cloud snapshot. Edits made here while it was
   * being downloaded are compared again inside the transaction. Returns books that just became
   * private or were deleted, whose files are gone from this device.
   */
  async applyRemote(ws: string, remote: RemoteSnapshot, captured: PendingRow[], guard: () => void = () => {}): Promise<{ withdrawn: string[]; books: number }> {
    const { db } = this;
    const result = await db.transaction('rw', db.tables, async () => {
      guard();
      if ((await db.workspaces.get(ws))?.type !== 'account') throw new Error('WORKSPACE_GONE');
      const locals = await db.localRecords.where('ws').equals(ws).toArray();
      await db.localRecords.bulkDelete(locals.filter(item => covered(item.record, remote.records)).map(item => [ws, item.kind, item.id]));
      await db.mirrorRecords.where('ws').equals(ws).delete();
      await db.mirrorRecords.bulkPut([...remote.records.values()].map(record => row(ws, record)));
      const visible = new Map(remote.records);
      merge(locals.map(item => item.record), visible);
      const projection = project(visible);
      const before = await db.books.where('ws').equals(ws).primaryKeys();
      await db.books.where('ws').equals(ws).delete();
      await db.books.bulkPut(projection.books.map(book => ({ ws, ...book })));
      await db.annotations.where('ws').equals(ws).delete();
      await db.annotations.bulkPut(projection.annotations.map(annotation => ({ ws, ...annotation })));
      const shown = new Set(projection.books.map(book => book.hash));
      await db.blobs.where('ws').equals(ws).filter(item => !shown.has(item.hash)).delete();
      await db.downloads.where('ws').equals(ws).filter(item => !shown.has(item.hash)).delete();
      const pruned = await this.prune(captured, remote.records);
      const listed = new Set(remote.segments), previous = await db.syncHeads.get(ws), now = this.clock();
      await db.segments.where('ws').equals(ws).filter(item => !listed.has(item.digest)).delete();
      await db.syncHeads.put({ ws, complete: true, segments: remote.segments, snapshotAt: now, cloudConfirmedAt: pruned ? now : previous?.cloudConfirmedAt ?? null });
      await this.touch(ws);
      return { withdrawn: before.map(([, hash]) => hash).filter(hash => !shown.has(hash)), books: shown.size };
    });
    this.notify(ws);
    return result;
  }
  /** The cloud still lists exactly the known segments: only the time of the check changes. */
  async confirmUnchanged(ws: string, guard: () => void = () => {}): Promise<number> {
    const { db } = this;
    const books = await db.transaction('rw', db.workspaces, db.syncHeads, db.books, async () => {
      guard();
      await db.syncHeads.update(ws, { snapshotAt: this.clock() });
      await this.touch(ws);
      return db.books.where('ws').equals(ws).count();
    });
    this.notify(ws);
    return books;
  }
  /** Records read back from a segment this device published enter the mirror; the versions they cover leave the queue. */
  async confirmPublished(ws: string, segment: { digest: string; records: SyncRecord[] }, captured: PendingRow[], guard: () => void = () => {}): Promise<void> {
    const { db } = this;
    await db.transaction('rw', [db.workspaces, db.mirrorRecords, db.localRecords, db.pending, db.syncHeads], async () => {
      guard();
      const head = await db.syncHeads.get(ws);
      if (!head) throw new Error('WORKSPACE_GONE');
      const confirmed = new Map<string, SyncRecord>();
      for (const record of segment.records) {
        const winner = newer((await db.mirrorRecords.get([ws, record.kind, record.id]))?.record, record)!;
        confirmed.set(recordKey(record), winner);
        await db.mirrorRecords.put(row(ws, winner));
        const local = await db.localRecords.get([ws, record.kind, record.id]);
        if (local && covered(local.record, confirmed)) await db.localRecords.delete([ws, record.kind, record.id]);
      }
      await this.prune(captured, confirmed);
      await db.syncHeads.put({ ...head, segments: [...new Set([...head.segments, segment.digest])], cloudConfirmedAt: this.clock() });
      await this.touch(ws);
    });
    this.notify(ws);
  }
  /** Books whose pending rows must wait: private ones, and ones without a public entry. */
  async publishable(ws: string, captured: PendingRow[]): Promise<PendingRow[]> {
    const { db } = this;
    return db.transaction('r', db.books, db.mirrorRecords, async () => {
      const keep: PendingRow[] = [];
      for (const item of captured) if (await db.books.get([ws, item.id]) && !isHidden((await db.mirrorRecords.get([ws, RecordKind.BOOK_HIDDEN, item.id]))?.record)) keep.push(item);
      return keep;
    });
  }
  /** Removes exactly the captured versions that `cloud` covers, if they are still what was captured. */
  private async prune(captured: PendingRow[], cloud: Map<string, SyncRecord>): Promise<number> {
    let removed = 0;
    for (const item of captured) {
      if (!covered(item.record, cloud)) continue;
      const key: [string, string, string, string] = [item.ws, item.kind, item.id, item.versionId];
      const current = await this.db.pending.get(key);
      if (!current || canonical(current.record) !== canonical(item.record)) continue;
      await this.db.pending.delete(key); removed++;
    }
    return removed;
  }

  // --- Files ------------------------------------------------------------------------------

  /** Stores a downloaded file if its book may still be shown. */
  async putBlob(ws: string, file: Omit<BlobRow, 'ws' | 'storedAt'>, guard: () => void = () => {}): Promise<void> {
    const { db } = this;
    await db.transaction('rw', [db.workspaces, db.books, db.blobs, db.downloads], async () => {
      guard();
      if (!await db.books.get([ws, file.hash])) throw new Error('BOOK_NOT_AVAILABLE');
      await db.blobs.put({ ws, ...file, storedAt: this.clock() });
      await db.downloads.delete([ws, file.hash, file.variant]);
      await this.touch(ws);
    });
    this.notify(ws);
  }
  async removeBlob(ws: string, hash: string): Promise<void> {
    const { db } = this;
    await db.transaction('rw', [db.workspaces, db.blobs], async () => { await db.blobs.delete([ws, hash, 'book']); await this.touch(ws); });
    this.notify(ws);
  }
  async failDownload(ws: string, failure: Omit<DownloadRow, 'ws' | 'at'>): Promise<void> {
    const { db } = this;
    await db.transaction('rw', [db.workspaces, db.books, db.downloads], async () => {
      if (!await db.books.get([ws, failure.hash])) return;
      await db.downloads.put({ ws, ...failure, at: this.clock() });
      await this.touch(ws);
    });
    this.notify(ws);
  }
  async downloads(ws: string): Promise<DownloadRow[]> { return this.db.downloads.where('ws').equals(ws).toArray(); }

  // --- Settings ---------------------------------------------------------------------------

  async policy(ws: string): Promise<PolicyRow | undefined> { return this.db.policy.get(ws); }
  async savePolicy(policy: PolicyRow): Promise<void> { await this.db.policy.put(policy); }
  async setting<T>(key: string, ws = GLOBAL): Promise<T | undefined> { return (await this.db.settings.get([ws, key]))?.value as T | undefined; }
  async saveSetting(key: string, value: unknown, ws = GLOBAL): Promise<void> { await this.db.settings.put({ ws, key, value }); }

  private async touch(ws: string): Promise<void> { await this.db.workspaces.where('id').equals(ws).modify(item => { item.revision++; }); }
}

function covered(record: SyncRecord, cloud: Map<string, SyncRecord>): boolean {
  const remote = cloud.get(recordKey(record));
  return remote !== undefined && compare(record, remote) <= 0;
}
function view(item: WorkspaceRow): WorkspaceView {
  const label = item.type === 'local' ? '本机' : `${new URL(item.baseURL).hostname}${item.folder ? ` / ${item.folder}` : ''}`;
  return { id: item.id, type: item.type, label, baseURL: item.baseURL, folder: item.folder, username: item.username };
}
