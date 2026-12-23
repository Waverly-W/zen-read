// What the interface may see of the merged records. Everything the user can list, search or
// open comes from here, never from the raw mirror, so private books cannot leak through a
// forgotten filter.
import { FORMATS } from '@zen-read/sync-core/layout';
import { RecordKind } from '@zen-read/sync-core/record';
import type { AnnotationType, AnnotationView } from './contracts';

export type SyncRecord = { kind: string; id: string; updatedAt: number; device: string; deleted: boolean; data?: Record<string, unknown> };
export type BookRow = { hash: string; title: string; author: string; format: string; group: string | null; createdAt: number; location: string | null; progress: number; readAt: number | null };
export type Projection = { books: BookRow[]; annotations: AnnotationView[]; hidden: Set<string> };

const TYPES: Record<string, AnnotationType> = { HIGHLIGHT: 'highlight', UNDERLINE: 'underline', BOOKMARK: 'bookmark' };
const live = (record: SyncRecord | undefined): Record<string, unknown> | undefined => record && !record.deleted ? record.data : undefined;
const str = (value: unknown): string => typeof value === 'string' ? value : '';
const num = (value: unknown): number => typeof value === 'number' && Number.isFinite(value) ? value : 0;

export function isHidden(record: SyncRecord | undefined): boolean {
  const data = live(record);
  // Anything but a clear "not hidden" stays private.
  return data !== undefined && data.hidden !== false;
}
export function openable(format: string): boolean { return format === 'EPUB' && Object.hasOwn(FORMATS, format); }

function folderPath(records: Map<string, SyncRecord>, id: unknown): string | null {
  const names: string[] = [], seen = new Set<string>();
  let cursor = str(id);
  while (cursor && !seen.has(cursor)) {
    seen.add(cursor);
    const group = live(records.get(`${RecordKind.GROUP}/${cursor}`));
    if (!group) break;
    names.unshift(str(group.name));
    cursor = str(live(records.get(`${RecordKind.GROUP_PARENT}/${cursor}`))?.parent);
  }
  return names.length ? names.join(' / ') : null;
}

export function bookRow(records: Map<string, SyncRecord>, hash: string): BookRow | null {
  const data = live(records.get(`${RecordKind.BOOK}/${hash}`));
  if (!data || typeof data.title !== 'string' || typeof data.format !== 'string' || isHidden(records.get(`${RecordKind.BOOK_HIDDEN}/${hash}`))) return null;
  const read = records.get(`${RecordKind.PROGRESS}/${hash}`), place = live(read);
  return {
    hash, title: data.title, author: str(data.author), format: data.format, createdAt: num(data.createdAt),
    group: folderPath(records, live(records.get(`${RecordKind.BOOK_GROUP}/${hash}`))?.group),
    location: str(place?.location) || null, progress: Math.max(0, Math.min(1, num(place?.progress))), readAt: place ? read!.updatedAt : null,
  };
}

export function project(records: Map<string, SyncRecord>): Projection {
  const books = new Map<string, BookRow>(), hidden = new Set<string>();
  const annotations = new Map<string, AnnotationView>();
  for (const record of records.values()) {
    if (record.kind === RecordKind.BOOK_HIDDEN && isHidden(record)) hidden.add(record.id);
    if (record.kind !== RecordKind.BOOK) continue;
    const row = bookRow(records, record.id);
    if (row) books.set(row.hash, row);
  }
  for (const record of records.values()) {
    const data = record.kind === RecordKind.ANNOTATION ? live(record) : undefined;
    const type = TYPES[str(data?.type)];
    if (!data || !type || !books.has(str(data.book)) || !str(data.cfi).startsWith('epubcfi(')) continue;
    const tags = live(records.get(`${RecordKind.ANNOTATION_TAGS}/${record.id}`))?.tags;
    const view: AnnotationView = {
      uuid: record.id, book: str(data.book), type, cfi: str(data.cfi), text: str(data.text), chapter: str(data.chapter), color: str(data.color),
      note: str(data.note), position: num(data.position), createdAt: num(data.createdAt), updatedAt: record.updatedAt,
      tags: Array.isArray(tags) ? tags.filter((tag): tag is string => typeof tag === 'string') : [],
    };
    // Two devices can mark the same passage. The app keeps the later edit, then the larger id;
    // here the loser is only not shown, nothing is written.
    const key = JSON.stringify([view.book, view.type, view.cfi]), other = annotations.get(key);
    if (!other || view.updatedAt > other.updatedAt || (view.updatedAt === other.updatedAt && view.uuid > other.uuid)) annotations.set(key, view);
  }
  return { books: [...books.values()], annotations: [...annotations.values()], hidden };
}
