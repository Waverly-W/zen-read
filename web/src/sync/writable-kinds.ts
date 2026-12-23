import { RecordKind } from '@zen-read/sync-core/record';
/** Record kinds this client may publish. M1: reading progress. Extending this needs a review of the write path. */
export const WRITABLE: ReadonlySet<string> = new Set([RecordKind.PROGRESS]);
