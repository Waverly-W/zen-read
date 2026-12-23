// What the interface may see of the merged records. Everything the user can list, search or
// open comes from here, never from the raw mirror, so private books cannot leak through a
// forgotten filter.
import { FORMATS } from '@zen-read/sync-core/layout';
import { RecordKind } from '@zen-read/sync-core/record';
import type { AnnotationType, AnnotationView } from './contracts';

export type SyncRecord = { kind: string; id: string; updatedAt: number; device: string; deleted: boolean; data?: Record<string, unknown> };
export type BookRow = { hash: string; title: string; author: string; format: string; group: string | null; createdAt: number; location: string | null; progress: number; readAt: number | null };
/** `duplicates`: marks of the same passage that lost against another one and have to be deleted. */
export type Projection = { books: BookRow[]; annotations: AnnotationView[]; duplicates: AnnotationView[]; hidden: Set<string> };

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

/** One mark as the interface shows it; null when deleted or of a type unknown here. */
export function annotationView(record: SyncRecord, tagsRecord: SyncRecord | undefined): AnnotationView | null {
  const data = live(record), type = TYPES[str(data?.type)];
  if (!data || !type || !str(data.cfi).startsWith('epubcfi(')) return null;
  const tags = live(tagsRecord)?.tags;
  return {
    uuid: record.id, book: str(data.book), type, cfi: str(data.cfi), text: str(data.text), chapter: str(data.chapter), color: str(data.color),
    note: str(data.note), position: num(data.position), createdAt: num(data.createdAt), updatedAt: record.updatedAt,
    tags: Array.isArray(tags) ? tags.filter((tag): tag is string => typeof tag === 'string') : [],
  };
}

export function project(records: Map<string, SyncRecord>): Projection {
  const books = new Map<string, BookRow>(), hidden = new Set<string>();
  const annotations = new Map<string, AnnotationView>(), duplicates: AnnotationView[] = [];
  for (const record of records.values()) {
    if (record.kind === RecordKind.BOOK_HIDDEN && isHidden(record)) hidden.add(record.id);
    if (record.kind !== RecordKind.BOOK) continue;
    const row = bookRow(records, record.id);
    if (row) books.set(row.hash, row);
  }
  for (const record of records.values()) {
    const view = record.kind === RecordKind.ANNOTATION ? annotationView(record, records.get(`${RecordKind.ANNOTATION_TAGS}/${record.id}`)) : null;
    if (!view || !books.has(view.book)) continue;
    // Two devices can mark the same passage. Every device keeps the later edit, then the larger id.
    const key = JSON.stringify([view.book, view.type, view.cfi]), other = annotations.get(key);
    const wins = !other || view.updatedAt > other.updatedAt || (view.updatedAt === other.updatedAt && view.uuid > other.uuid);
    if (other) duplicates.push(wins ? other : view);
    if (wins) annotations.set(key, view);
  }
  return { books: [...books.values()], annotations: [...annotations.values()], duplicates, hidden };
}
