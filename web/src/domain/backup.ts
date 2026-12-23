// A backup of one library as a file the reader keeps: readable records, optionally the books,
// and a manifest with digests. It holds the public part only (see `LibraryStorage.contents`),
// no user name or password (the label names the host), and it is not encrypted.
import { RecordKind, validated } from '@zen-read/sync-core/record';
import { sha256 } from '../security/digest';
import { imageType } from '../security/image';
import { LIMITS } from '../security/limits';
import type { LibraryContents, StoredFile } from '../storage/storage';
import type { BackupOrigin, WorkspaceView } from './contracts';
import { bookRow, type SyncRecord } from './projection';
import { crc32, openZip, writeZip } from './zip';

export const BACKUP_FORMAT = 'zenread-web-backup', BACKUP_VERSION = 1;
const MAX_MANIFEST = 32 * 1024 * 1024, MAX_COVER = 5 * 1024 * 1024;
const EXCLUDED = ['private-books', 'undecided-books', 'unknown-record-kinds', 'raw-sync-log', 'connection-and-password'];
const KINDS = new Set<string>([RecordKind.BOOK, RecordKind.PROGRESS, RecordKind.ANNOTATION, RecordKind.ANNOTATION_TAGS, RecordKind.BOOK_GROUP, RecordKind.GROUP, RecordKind.GROUP_PARENT]);
const EDITS = new Set<string>([RecordKind.PROGRESS, RecordKind.ANNOTATION]);
type FileEntry = { name: string; size: number; sha256: string };
type Manifest = { format: string; version: number; createdAt: number; build: string; library: { id: string; label: string }; includesBooks: boolean; counts: { books: number; annotations: number; unsynced: number }; excluded: string[]; files: FileEntry[] };
export type OpenedBackup = { origin: BackupOrigin; contents: LibraryContents; files: StoredFile[] };
const live = (records: SyncRecord[], kind: string): number => records.filter(record => record.kind === kind && !record.deleted).length;
const nameOf = ({ hash, variant }: StoredFile): string => variant === 'book' ? `books/${hash}.epub` : `covers/${hash}`;

export async function createBackup(source: { workspace: WorkspaceView; contents: LibraryContents; files: StoredFile[] }, options: { includeBooks: boolean; build: string; now: number }): Promise<Blob> {
  const { workspace, contents } = source;
  if (workspace.type === 'backup') throw new Error('WRONG_LIBRARY');
  const entries: { name: string; data: Blob; crc: number }[] = [], files: FileEntry[] = [];
  const add = async (name: string, data: Blob): Promise<string> => {
    const bytes = await data.arrayBuffer(), digest = await sha256(bytes);
    entries.push({ name, data, crc: crc32(new Uint8Array(bytes)) }); files.push({ name, size: bytes.byteLength, sha256: digest });
    return digest;
  };
  await add('records.json', new Blob([JSON.stringify(contents, null, 1)]));
  for (const file of source.files) if (file.variant === 'cover' || options.includeBooks) if (await add(nameOf(file), file.blob) !== file.hash && file.variant === 'book') throw new Error('BOOK_CORRUPT');
  const manifest: Manifest = {
    format: BACKUP_FORMAT, version: BACKUP_VERSION, createdAt: options.now, build: options.build, library: { id: workspace.id, label: workspace.label }, includesBooks: options.includeBooks,
    counts: { books: live(contents.records, RecordKind.BOOK), annotations: live(contents.records, RecordKind.ANNOTATION), unsynced: contents.unsynced.length }, excluded: EXCLUDED, files,
  };
  const data = new Blob([JSON.stringify(manifest, null, 1)]);
  return writeZip([{ name: 'manifest.json', data, crc: crc32(new Uint8Array(await data.arrayBuffer())) }, ...entries]);
}

/** Checks the whole file before anything is stored. Throws NOT_BACKUP, BACKUP_NEWER or BACKUP_DAMAGED. */
export async function readBackup(file: Blob, checkImage: (image: Blob) => Promise<void>): Promise<OpenedBackup> {
  const zip = await openZip(file, 'NOT_BACKUP'), damaged = (): never => { throw new Error('BACKUP_DAMAGED'); };
  const json = async (bytes: Uint8Array): Promise<Record<string, unknown>> => { try { const value: unknown = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes)); return isObject(value) ? value : damaged(); } catch { return damaged(); } };
  const manifest = await json(await zip.read('manifest.json', MAX_MANIFEST));
  if (manifest.format !== BACKUP_FORMAT || !Number.isInteger(manifest.version)) throw new Error('NOT_BACKUP');
  if (manifest.version as number > BACKUP_VERSION) throw new Error('BACKUP_NEWER');
  const { library, createdAt } = manifest;
  if (!isObject(library) || typeof library.id !== 'string' || !/^(?:local:[0-9a-f-]{36}|account:[0-9a-f]{64})$/.test(library.id) || typeof library.label !== 'string' || !Number.isSafeInteger(createdAt) || !Array.isArray(manifest.files)) return damaged();
  const listed = new Map<string, FileEntry>();
  for (const item of manifest.files as unknown[]) { if (!isObject(item) || typeof item.name !== 'string' || typeof item.sha256 !== 'string') return damaged(); listed.set(item.name, item as FileEntry); }
  const verified = async (name: string, limit: number): Promise<{ blob: Blob; bytes: ArrayBuffer }> => {
    const blob = await zip.blob(name, limit).catch(damaged), bytes = await blob.arrayBuffer();
    return await sha256(bytes) === listed.get(name)?.sha256 ? { blob, bytes } : damaged();
  };

  const { records: rawRecords, unsynced: rawUnsynced } = await json(new Uint8Array((await verified('records.json', LIMITS.snapshotBytes)).bytes));
  if (!Array.isArray(rawRecords) || !Array.isArray(rawUnsynced) || rawRecords.length + rawUnsynced.length > LIMITS.snapshotRecords) return damaged();
  const parse = (raw: unknown, kinds: Set<string>): SyncRecord => { const record = validated(raw) as SyncRecord | null; return record && kinds.has(record.kind) ? record : damaged(); };
  const records = (rawRecords as unknown[]).map(raw => parse(raw, KINDS)), visible = new Map(records.map(record => [`${record.kind}/${record.id}`, record]));
  const books = new Set(records.filter(record => record.kind === RecordKind.BOOK).map(record => record.id));
  for (const hash of books) if (!/^[0-9a-f]{64}$/.test(hash) || !bookRow(visible, hash)) return damaged();
  const unsynced = (rawUnsynced as unknown[]).map(raw => { if (!isObject(raw) || typeof raw.book !== 'string' || !books.has(raw.book)) return damaged(); return { book: raw.book, record: parse(raw.record, EDITS) }; });
  const annotated = (record: SyncRecord, book?: string): boolean => { const at = record.data?.book; return typeof at === 'string' && books.has(at) && (book === undefined || at === book); };
  if (records.some(record => record.kind === RecordKind.ANNOTATION && !annotated(record)) || unsynced.some(({ book, record }) => record.kind === RecordKind.PROGRESS ? record.id !== book : !record.deleted && !annotated(record, book))) return damaged();

  const files: StoredFile[] = [];
  for (const name of listed.keys()) {
    const match = /^(?:books\/([0-9a-f]{64})\.epub|covers\/([0-9a-f]{64}))$/.exec(name), hash = match?.[1] ?? match?.[2];
    if (!hash) continue;
    if (!books.has(hash)) return damaged();
    if (match![1]) {
      const { blob } = await verified(name, LIMITS.fileBytes);
      if (listed.get(name)!.sha256 !== hash) return damaged();
      files.push({ hash, variant: 'book', blob: blob.slice(0, blob.size, 'application/epub+zip') });
    } else {
      const { blob, bytes } = await verified(name, MAX_COVER), type = imageType(new Uint8Array(bytes)) ?? damaged(), image = blob.slice(0, blob.size, type);
      await checkImage(image).catch(damaged);
      files.push({ hash, variant: 'cover', blob: image });
    }
  }
  return { origin: { source: library.id, sourceType: library.id.startsWith('local:') ? 'local' : 'account', label: library.label.slice(0, 200), createdAt: createdAt as number }, contents: { records, unsynced }, files };
}
function isObject(value: unknown): value is Record<string, unknown> { return typeof value === 'object' && value !== null && !Array.isArray(value); }
