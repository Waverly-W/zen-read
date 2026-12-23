import { storageCode } from '../storage/schema';

/** A failed step with a stable code. Details name files and statuses, never credentials or content. */
export class SyncFailure extends Error {
  constructor(readonly code: string, readonly detail: string | null = null) { super(code); this.name = 'SyncFailure'; }
}
export function failureOf(error: unknown): { code: string; detail: string | null } {
  if (error instanceof SyncFailure) return { code: error.code, detail: error.detail };
  if (error instanceof DOMException && error.name === 'AbortError') return { code: 'CANCELLED', detail: null };
  return { code: storageCode(error), detail: null };
}
