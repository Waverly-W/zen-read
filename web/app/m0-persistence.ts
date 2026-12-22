export type PersistenceResult =
  | { state: 'unknown' | 'granted' | 'denied' | 'unsupported' }
  | { state: 'error'; code: 'QUERY_FAILED' | 'REQUEST_FAILED' };

export interface PersistenceStorageLike {
  persisted?: () => Promise<boolean>;
  persist?: () => Promise<boolean>;
}

export async function queryPersistence(storageLike: PersistenceStorageLike | null | undefined): Promise<PersistenceResult> {
  try {
    if (typeof storageLike?.persisted !== 'function') return { state: 'unsupported' };
    return { state: await storageLike.persisted() ? 'granted' : 'unknown' };
  } catch {
    return { state: 'error', code: 'QUERY_FAILED' };
  }
}

export async function requestPersistence(storageLike: PersistenceStorageLike | null | undefined): Promise<PersistenceResult> {
  try {
    if (typeof storageLike?.persist !== 'function') return { state: 'unsupported' };
    return { state: await storageLike.persist() ? 'granted' : 'denied' };
  } catch {
    return { state: 'error', code: 'REQUEST_FAILED' };
  }
}
