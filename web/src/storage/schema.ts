import Dexie, { type Table } from 'dexie';
import type { AnnotationView, BackupOrigin, WorkspaceType } from '../domain/contracts';
import type { BookRow, SyncRecord } from '../domain/projection';

export const SCHEMA_VERSION = 1;
export type WorkspaceRow = { id: string; type: WorkspaceType; identityVersion: 1; identityTuple: string; baseURL: string; folder: string; username: string; device: string; revision: number; createdAt: number; backup?: BackupOrigin };
export type RecordRow = { ws: string; kind: string; id: string; record: SyncRecord };
/** One immutable version of a row changed here. Several can wait for the same row. `book` says whose
 * privacy decides about it, also for deletions, which carry no data; M1 rows lack it. */
export type PendingRow = RecordRow & { versionId: string; createdAt: number; book?: string };
export const bookOf = (item: PendingRow): string => item.book ?? item.id;
export type HeadRow = { ws: string; complete: boolean; segments: string[]; snapshotAt: number; cloudConfirmedAt: number | null };
export type SegmentRow = { ws: string; digest: string; bytes: ArrayBuffer };
export type BlobVariant = 'book' | 'cover';
export type BlobRow = { ws: string; hash: string; variant: BlobVariant; blob: Blob; digest: string; storedAt: number };
export type DownloadRow = { ws: string; hash: string; variant: BlobVariant; state: 'missing' | 'failed'; error: string; at: number };
export type PolicyRow = { ws: string; blockedUntil: number; lastBusy: number; failures: number; moveSupported: boolean | null };
export type SettingRow = { ws: string; key: string; value: unknown };

/** Every table with user data is keyed by workspace, so no query can cross accounts by accident. */
export class ZenDatabase extends Dexie {
  workspaces!: Table<WorkspaceRow, string>;
  mirrorRecords!: Table<RecordRow, [string, string, string]>;
  localRecords!: Table<RecordRow, [string, string, string]>;
  pending!: Table<PendingRow, [string, string, string, string]>;
  syncHeads!: Table<HeadRow, string>;
  segments!: Table<SegmentRow, [string, string]>;
  books!: Table<BookRow & { ws: string }, [string, string]>;
  annotations!: Table<AnnotationView & { ws: string }, [string, string]>;
  blobs!: Table<BlobRow, [string, string, BlobVariant]>;
  downloads!: Table<DownloadRow, [string, string, BlobVariant]>;
  policy!: Table<PolicyRow, string>;
  settings!: Table<SettingRow, [string, string]>;
  constructor(name: string, options?: { indexedDB: IDBFactory; IDBKeyRange: typeof IDBKeyRange }) {
    super(name, options);
    this.version(SCHEMA_VERSION).stores({
      workspaces: 'id, type',
      mirrorRecords: '[ws+kind+id], ws',
      localRecords: '[ws+kind+id], ws',
      pending: '[ws+kind+id+versionId], ws',
      syncHeads: 'ws',
      segments: '[ws+digest], ws',
      books: '[ws+hash], ws',
      annotations: '[ws+uuid], ws, [ws+book]',
      blobs: '[ws+hash+variant], ws',
      downloads: '[ws+hash+variant], ws',
      policy: 'ws',
      settings: '[ws+key], ws',
    });
  }
}

/** The version of an existing database, 0 when there is none. Never creates or changes one. */
export function installedVersion(factory: IDBFactory, name: string): Promise<number> {
  return new Promise((resolve, reject) => {
    const request = factory.open(name);
    let missing = false;
    // Only a database that does not exist yet needs an upgrade here; abort so none is left behind.
    request.onupgradeneeded = () => { missing = true; request.transaction!.abort(); };
    request.onsuccess = () => { const { version } = request.result; request.result.close(); resolve(version); };
    request.onerror = event => { event.preventDefault(); if (missing) resolve(0); else reject(request.error ?? new Error('STORAGE_FAILED')); };
  });
}
/** Opens the library, refusing one that a newer release has already upgraded. */
export async function openDatabase(name = 'zen-read', options?: { indexedDB: IDBFactory; IDBKeyRange: typeof IDBKeyRange }): Promise<ZenDatabase> {
  // Checked first: Dexie would open a newer database and add this version's tables to it.
  if (await installedVersion(options?.indexedDB ?? indexedDB, name) > SCHEMA_VERSION * 10) throw new Error('DATABASE_NEWER');
  const db = new ZenDatabase(name, options);
  await db.open();
  return db;
}
export function storageCode(error: unknown): string {
  const seen = new Set<unknown>();
  for (let current = error; current && typeof current === 'object' && !seen.has(current); current = (current as { inner?: unknown }).inner) {
    seen.add(current);
    const { name, message } = current as { name?: string; message?: string };
    if (name === 'QuotaExceededError' || /quota/i.test(message ?? '')) return 'QUOTA_EXCEEDED';
    if (name === 'DatabaseClosedError' || name === 'InvalidStateError') return 'DATABASE_CLOSED';
    if (/^[A-Z][A-Z0-9_]+$/.test(message ?? '')) return message!;
  }
  return 'STORAGE_FAILED';
}
