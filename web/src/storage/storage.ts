// The only code that writes the library. Every method is one short transaction without network
// waits: records, what the interface sees and the pending queue change together or not at all.
import { compare, merge } from '@zen-read/sync-core/merge';
import { RecordKind, canonical, progressRecord, recordKey } from '@zen-read/sync-core/record';
import { changedMark, newMark, removedMark } from '../domain/annotations';
import type { AnnotationView, Availability, BackupOrigin, BookView, MarkChange, MarkDraft, ReadingLocation, Snapshot, SyncStatus, WorkspaceType, WorkspaceView } from '../domain/contracts';
import { annotationView, bookRow, isHidden, openable, project, type SyncRecord } from '../domain/projection';
import type { NormalizedAccount } from '../security/url';
import { bookOf, type BlobRow, type BlobVariant, type DownloadRow, type PendingRow, type PolicyRow, type RecordRow, type WorkspaceRow, type ZenDatabase } from './schema';

export type RemoteSnapshot = { records: Map<string, SyncRecord>; segments: string[] };
/** What a backup may hold of one library: the listed books and what belongs to them. */
export type LibraryContents = { records: SyncRecord[]; unsynced: { book: string; record: SyncRecord }[] };
export type StoredFile = { hash: string; variant: BlobVariant; blob: Blob };
/** `changed`: records taken over. `withoutFile`: local books left out because neither side has the file. */
export type MergeResult = { changed: number; withoutFile: number };
export type StorageOptions = { clock?: () => number; uuid?: () => string; notify?: (ws: string) => void };
const GLOBAL = 'global';
const ORDER: Record<WorkspaceType, number> = { local: 0, account: 1, backup: 2 };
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
    const views = rows.sort((a, b) => ORDER[a.type] - ORDER[b.type] || a.createdAt - b.createdAt).map(view);
    // The host and folder name an account; the user name is added only where that is not enough.
    return views.map(item => views.some(other => item.username && other !== item && other.label === item.label) ? { ...item, label: `${item.label} (${item.username})` } : item);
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
        db.pending.where('ws').equals(ws).toArray(), db.syncHeads.get(ws),
      ]);
      const shown = new Set(rows.map(book => book.hash)), stored = new Set(blobs.map(([, hash, variant]) => `${variant}/${hash}`));
      const failures = new Map(downloads.filter(item => item.variant === 'book').map(item => [item.hash, item]));
      const books = rows.map((book): BookView => {
        const failure = failures.get(book.hash);
        const availability: Availability = !openable(book.format) ? 'unsupported' : stored.has(`book/${book.hash}`) ? 'ready'
          : workspace.type === 'backup' ? 'absent' : downloading.has(book.hash) ? 'downloading' : failure?.state ?? 'remote';
        return {
          hash: book.hash, title: book.title, author: book.author, format: book.format, group: book.group, createdAt: book.createdAt,
          location: book.location, progress: book.progress, readAt: book.readAt, availability,
          downloadError: availability === 'failed' ? failure!.error : null, hasCover: stored.has(`cover/${book.hash}`),
        };
      });
      books.sort((a, b) => (b.readAt ?? 0) - (a.readAt ?? 0) || b.createdAt - a.createdAt || (a.hash < b.hash ? -1 : 1));
      return {
        workspace: view(workspace), revision: workspace.revision, books, policyReady: workspace.type !== 'account' || head?.complete === true,
        // Rows of books that became private wait silently; a count would say that they exist.
        pending: new Set(pending.filter(item => shown.has(bookOf(item))).map(item => `${item.kind}/${item.id}`)).size,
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
    await db.transaction('rw', [db.workspaces, db.localRecords, db.books, db.annotations, db.blobs], async () => {
      if ((await db.workspaces.get(ws))?.type !== 'local') throw new Error('NOT_LOCAL_WORKSPACE');
      const marks = await db.annotations.where('[ws+book]').equals([ws, hash]).primaryKeys();
      await db.localRecords.bulkDelete(marks.flatMap(([, uuid]) => [RecordKind.ANNOTATION, RecordKind.ANNOTATION_TAGS].map(kind => [ws, kind, uuid] as [string, string, string])));
      await db.annotations.bulkDelete(marks);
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
      if (!workspace || !shown || workspace.type === 'backup') throw new Error('BOOK_NOT_AVAILABLE');
      const known = await this.known(ws, RecordKind.PROGRESS, book);
      const next = progressRecord({ book, location: location.cfi, progress: location.fraction, updatedAt: Math.max(this.clock(), (known?.updatedAt ?? 0) + 1), device: workspace.device }) as SyncRecord;
      await this.record(workspace, book, next);
      await db.books.put({ ...shown, location: location.cfi, progress: next.data!.progress as number, readAt: next.updatedAt });
      await this.touch(ws);
      return next;
    });
    this.notify(ws);
    return record;
  }

  /** Marks a passage or page, or restyles the mark that is already exactly there. */
  async writeMark(ws: string, book: string, draft: MarkDraft): Promise<AnnotationView> {
    return this.editing(ws, book, async workspace => {
      const there = (await this.db.annotations.where('[ws+book]').equals([ws, book]).toArray()).filter(item => item.cfi === draft.cfi && (item.type === 'bookmark') === (draft.type === 'bookmark'));
      const existing = there.find(item => item.type === draft.type) ?? there[0];
      if (existing) return this.change(workspace, existing, { ...(draft.type === 'bookmark' ? {} : { type: draft.type }), color: draft.color, ...(draft.note === undefined ? {} : { note: draft.note }) });
      const now = this.clock(), next = newMark(this.uuid(), book, draft, now, { updatedAt: now, device: workspace.device });
      return this.show(workspace, book, next, []);
    });
  }
  async changeMark(ws: string, book: string, uuid: string, change: MarkChange): Promise<AnnotationView> {
    return this.editing(ws, book, async workspace => {
      const shown = await this.db.annotations.get([ws, uuid]);
      if (shown?.book !== book) throw new Error('MARK_GONE');
      return this.change(workspace, shown, change);
    });
  }
  /** Marks that are already gone are no error. In accounts the deletion is a record that wins over every later edit. */
  async removeMarks(ws: string, book: string, uuids: string[]): Promise<void> {
    await this.editing(ws, book, async workspace => { for (const uuid of uuids) if ((await this.db.annotations.get([ws, uuid]))?.book === book) await this.bury(workspace, book, uuid); });
  }
  private async editing<T>(ws: string, book: string, work: (workspace: WorkspaceRow) => Promise<T>): Promise<T> {
    const { db } = this;
    const result = await db.transaction('rw', [db.workspaces, db.mirrorRecords, db.localRecords, db.pending, db.books, db.annotations], async () => {
      const [workspace, shown] = await Promise.all([db.workspaces.get(ws), db.books.get([ws, book])]);
      if (!workspace || !shown || workspace.type === 'backup') throw new Error('BOOK_NOT_AVAILABLE');
      const value = await work(workspace);
      await this.touch(ws);
      return value;
    });
    this.notify(ws);
    return result;
  }
  private async known(ws: string, kind: string, id: string): Promise<SyncRecord | undefined> {
    const key: [string, string, string] = [ws, kind, id];
    return newer((await this.db.mirrorRecords.get(key))?.record, (await this.db.localRecords.get(key))?.record);
  }
  private async change(workspace: WorkspaceRow, shown: AnnotationView, change: MarkChange): Promise<AnnotationView> {
    const { db } = this, known = await this.known(workspace.id, RecordKind.ANNOTATION, shown.uuid);
    if (!known || known.deleted) throw new Error('MARK_GONE');
    const next = changedMark(known, change, { updatedAt: Math.max(this.clock(), known.updatedAt + 1), device: workspace.device });
    if (canonical(next.data) === canonical(known.data)) return shown;
    // Restyling onto another mark of the same passage would delete that one, and its note.
    const type = change.type ?? shown.type;
    if (type !== shown.type && await db.annotations.where('[ws+book]').equals([workspace.id, shown.book]).filter(item => item.uuid !== shown.uuid && item.type === type && item.cfi === shown.cfi).count()) throw new Error('PASSAGE_TAKEN');
    return this.show(workspace, shown.book, next, shown.tags);
  }
  private async show(workspace: WorkspaceRow, book: string, record: SyncRecord, tags: string[]): Promise<AnnotationView> {
    await this.record(workspace, book, record);
    const view = { ...annotationView(record, undefined)!, tags };
    await this.db.annotations.put({ ws: workspace.id, ...view });
    return view;
  }
  /** Stores one edit made here. Accounts queue it as a new immutable version; local libraries have no queue. */
  private async record(workspace: WorkspaceRow, book: string, record: SyncRecord): Promise<void> {
    await this.db.localRecords.put(row(workspace.id, record));
    if (workspace.type === 'account') await this.db.pending.add({ ...row(workspace.id, record), book, versionId: this.uuid(), createdAt: this.clock() });
  }
  private async bury(workspace: WorkspaceRow, book: string, uuid: string): Promise<void> {
    const { db } = this, { id: ws } = workspace;
    if (workspace.type === 'account') {
      const known = await this.known(ws, RecordKind.ANNOTATION, uuid);
      await this.record(workspace, book, removedMark(uuid, { updatedAt: Math.max(this.clock(), (known?.updatedAt ?? 0) + 1), device: workspace.device }));
    } else await db.localRecords.bulkDelete([[ws, RecordKind.ANNOTATION, uuid], [ws, RecordKind.ANNOTATION_TAGS, uuid]]);
    await db.annotations.delete([ws, uuid]);
  }
  /** Rebuilds what the interface sees from the merged records and deletes duplicate marks, as every device does. */
  private async present(workspace: WorkspaceRow, visible: Map<string, SyncRecord>): Promise<Set<string>> {
    const { db } = this, { id: ws } = workspace, projection = project(visible);
    await db.books.where('ws').equals(ws).delete();
    await db.books.bulkPut(projection.books.map(book => ({ ws, ...book })));
    await db.annotations.where('ws').equals(ws).delete();
    await db.annotations.bulkPut(projection.annotations.map(annotation => ({ ws, ...annotation })));
    for (const loser of projection.duplicates) await this.bury(workspace, loser.book, loser.uuid);
    return new Set(projection.books.map(book => book.hash));
  }

  // --- Backups ----------------------------------------------------------------------------

  /** The public part of one library in one consistent read. Private books, unknown record kinds and the raw log stay out. */
  async contents(ws: string): Promise<{ workspace: WorkspaceView; contents: LibraryContents; files: StoredFile[] }> {
    const { db } = this;
    return db.transaction('r', [db.workspaces, db.mirrorRecords, db.localRecords, db.pending, db.books, db.annotations, db.blobs], async () => {
      const workspace = await db.workspaces.get(ws);
      if (!workspace) throw new Error('WORKSPACE_GONE');
      const [mirror, locals, pending, books, marks, files] = await Promise.all([db.mirrorRecords, db.localRecords, db.pending, db.books, db.annotations, db.blobs].map(table => table.where('ws').equals(ws).toArray())) as [RecordRow[], RecordRow[], PendingRow[], { hash: string }[], AnnotationView[], BlobRow[]];
      const visible = toMap([...mirror, ...locals]), shown = new Set(books.map(book => book.hash)), records: SyncRecord[] = [];
      const take = (kind: string, id: string): SyncRecord | undefined => { const record = visible.get(`${kind}/${id}`); if (!record || record.deleted) return undefined; visible.delete(`${kind}/${id}`); records.push(record); return record; };
      for (const hash of shown) {
        take(RecordKind.BOOK, hash); take(RecordKind.PROGRESS, hash);
        // Only the folders above a listed book; a folder of private books would tell of them.
        for (let group = take(RecordKind.BOOK_GROUP, hash)?.data?.group; typeof group === 'string' && take(RecordKind.GROUP, group); ) group = take(RecordKind.GROUP_PARENT, group)?.data?.parent;
      }
      for (const { uuid } of marks) { take(RecordKind.ANNOTATION, uuid); take(RecordKind.ANNOTATION_TAGS, uuid); }
      const unsynced = new Map<string, { book: string; record: SyncRecord }>();
      for (const item of pending) {
        const key = recordKey(item.record), other = unsynced.get(key);
        if (shown.has(bookOf(item)) && (!other || compare(item.record, other.record) > 0)) unsynced.set(key, { book: bookOf(item), record: item.record });
      }
      return { workspace: view(workspace), contents: { records, unsynced: [...unsynced.values()] }, files: files.filter(item => shown.has(item.hash)).map(({ hash, variant, blob }) => ({ hash, variant, blob })) };
    });
  }
  /** Opens checked backup contents as a separate read-only library. Nothing in it is ever sent. */
  async addBackup(backup: BackupOrigin, { records, unsynced }: LibraryContents, files: StoredFile[]): Promise<string> {
    const { db } = this, id = `backup:${this.uuid()}`, now = this.clock();
    // An M1 release does not know this type and needs an address that parses.
    const workspace: WorkspaceRow = { id, type: 'backup', identityVersion: 1, identityTuple: id, baseURL: 'https://backup.invalid/', folder: '', username: '', device: '', revision: 0, createdAt: now, backup };
    await db.transaction('rw', db.tables, async () => {
      await db.workspaces.add(workspace);
      await db.localRecords.bulkPut(records.map(record => row(id, record)));
      await db.pending.bulkPut(unsynced.map(({ book, record }) => ({ ...row(id, record), book, versionId: this.uuid(), createdAt: now })));
      const shown = await this.present(workspace, toMap(records.map(record => row(id, record))));
      await db.blobs.bulkPut(files.filter(file => shown.has(file.hash)).map(file => ({ ws: id, ...file, digest: file.variant === 'book' ? file.hash : '', storedAt: now })));
    });
    this.notify(id);
    return id;
  }
  /**
   * Takes a backup into a library, by the rules of a sync: per record the later edit wins and
   * deletions stay. A local library gets everything. An account gets only the edits that were
   * waiting when the backup was made, because all others are in the cloud or were changed there.
   */
  async mergeBackup(from: string, to: string): Promise<MergeResult> {
    const { db } = this;
    const result = await db.transaction('rw', db.tables, async () => {
      const [source, target] = await Promise.all([db.workspaces.get(from), db.workspaces.get(to)]);
      if (source?.type !== 'backup' || !source.backup || !target || target.type !== source.backup.sourceType || (target.type === 'account' && target.id !== source.backup.source)) throw new Error('WRONG_LIBRARY');
      const isLocal = target.type === 'local', unsynced = await db.pending.where('ws').equals(from).toArray();
      let changed = 0, withoutFile = 0;
      const usable = new Set<string>();
      for (const book of await db.books.where('ws').equals(isLocal ? from : to).toArray()) {
        if (!isLocal) { usable.add(book.hash); continue; }
        const file = await db.blobs.get([from, book.hash, 'book']);
        if (!file && !await db.blobs.get([to, book.hash, 'book'])) { withoutFile++; continue; }
        usable.add(book.hash);
        for (const variant of ['book', 'cover'] as const) {
          const blob = await db.blobs.get([from, book.hash, variant]);
          if (blob && !await db.blobs.get([to, book.hash, variant])) await db.blobs.put({ ...blob, ws: to });
        }
      }
      const marks = new Map((await db.annotations.where('ws').equals(from).toArray()).map(item => [item.uuid, item.book]));
      const candidates = isLocal ? (await db.localRecords.where('ws').equals(from).toArray()).map(({ record }) => ({ record, book: marks.get(record.id) ?? record.id })) : unsynced.map(item => ({ record: item.record, book: bookOf(item) }));
      for (const { record, book } of candidates) {
        if (!usable.has(book)) continue;
        const known = await this.known(to, record.kind, record.id);
        if (known && compare(record, known) <= 0) continue;
        await this.record(target, book, record); changed++;
      }
      const [mirror, locals] = await Promise.all([db.mirrorRecords.where('ws').equals(to).toArray(), db.localRecords.where('ws').equals(to).toArray()]);
      await this.present(target, toMap([...mirror, ...locals]));
      await this.touch(to);
      return { changed, withoutFile };
    });
    this.notify(to);
    return result;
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
      const workspace = await db.workspaces.get(ws);
      if (workspace?.type !== 'account') throw new Error('WORKSPACE_GONE');
      const locals = await db.localRecords.where('ws').equals(ws).toArray();
      await db.localRecords.bulkDelete(locals.filter(item => covered(item.record, remote.records)).map(item => [ws, item.kind, item.id]));
      await db.mirrorRecords.where('ws').equals(ws).delete();
      await db.mirrorRecords.bulkPut([...remote.records.values()].map(record => row(ws, record)));
      const visible = new Map(remote.records);
      merge(locals.map(item => item.record), visible);
      const before = await db.books.where('ws').equals(ws).primaryKeys(), shown = await this.present(workspace, visible);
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
      for (const item of captured) if (await db.books.get([ws, bookOf(item)]) && !isHidden((await db.mirrorRecords.get([ws, RecordKind.BOOK_HIDDEN, bookOf(item)]))?.record)) keep.push(item);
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
const STAMP = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
function view(item: WorkspaceRow): WorkspaceView {
  const label = item.type === 'local' ? '本机' : item.backup ? `备份 ${STAMP.format(item.backup.createdAt)}` : `${new URL(item.baseURL).hostname}${item.folder ? ` / ${item.folder}` : ''}`;
  return { id: item.id, type: item.type, label, baseURL: item.baseURL, folder: item.folder, username: item.username, backup: item.backup ?? null };
}
