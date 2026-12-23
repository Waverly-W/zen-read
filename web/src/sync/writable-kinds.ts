import { RecordKind } from '@zen-read/sync-core/record';
/** Record kinds this client may publish. Tags, groups, privacy and books stay read-only. Extending this needs a review of the write path. */
export const WRITABLE: ReadonlySet<string> = new Set([RecordKind.PROGRESS, RecordKind.ANNOTATION]);
