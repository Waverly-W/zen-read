// Highlights, underlines, notes and bookmarks as synced records, with the rules of the app's
// `AnnotationRepository.kt`. Tags have their own record and clock and are never written here.
import { RecordKind, validated } from '@zen-read/sync-core/record';
import { LIMITS } from '../security/limits';
import type { AnnotationType, MarkChange, MarkDraft } from './contracts';
import type { SyncRecord } from './projection';

/** Highlight colours of the app (`HighlightColor`), in its menu order. */
export const COLORS = [['F6C945', '黄色'], ['7CCB8B', '绿色'], ['62B0F0', '蓝色'], ['F28CB1', '粉色'], ['B094EC', '紫色']] as const;
export const DEFAULT_COLOR = COLORS[0][0];
const NAMES: Record<AnnotationType, string> = { highlight: 'HIGHLIGHT', underline: 'UNDERLINE', bookmark: 'BOOKMARK' };

type Clock = { updatedAt: number; device: string };
function annotation(id: string, data: Record<string, unknown>, clock: Clock): SyncRecord {
  const { note, ...rest } = data, text = typeof note === 'string' ? note.trim() : '';
  if (text.length > LIMITS.note) throw new Error('NOTE_TOO_LONG');
  const record = validated({ kind: RecordKind.ANNOTATION, id, ...clock, deleted: false, data: { ...rest, ...(text ? { note: text } : {}) } }) as SyncRecord | null;
  if (!record) throw new Error('INVALID_MARK');
  return record;
}
export function newMark(id: string, book: string, draft: MarkDraft, createdAt: number, clock: Clock): SyncRecord {
  if (!draft.cfi.startsWith('epubcfi(') || draft.cfi.length > LIMITS.cfi || !(draft.position >= 0 && draft.position <= 1)) throw new Error('INVALID_MARK');
  // Four decimals survive the app's Float unchanged, as for reading progress.
  return annotation(id, { book, type: NAMES[draft.type], cfi: draft.cfi, text: draft.text, chapter: draft.chapter, color: draft.color, note: draft.note, position: Math.round(draft.position * 10_000) / 10_000, createdAt }, clock);
}
export function changedMark(record: SyncRecord, change: MarkChange, clock: Clock): SyncRecord {
  return annotation(record.id, { ...record.data, ...(change.type ? { type: NAMES[change.type] } : {}), ...(change.color ? { color: change.color } : {}), ...(change.note === undefined ? {} : { note: change.note }) }, clock);
}
export const removedMark = (id: string, clock: Clock): SyncRecord => ({ kind: RecordKind.ANNOTATION, id, ...clock, deleted: true });
