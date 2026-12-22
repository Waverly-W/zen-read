export type M0Style = { fontSize: number; lineHeight: number; theme: 'paper' | 'dark'; desktopPageInput: true; allowScript: false };
export type M0BookSnapshot = { id: string; file: File; cfi: string | null; style: M0Style };
type M0Record = M0BookSnapshot & { updatedAt: number };
export type M0Db = { get(id: string): Promise<M0Record | undefined>; put(record: M0Record): Promise<void>; delete?(id: string): Promise<void> };
export type LockManagerLike = { request<T>(name: string, options: { mode: 'exclusive'; ifAvailable: true }, callback: (lock: object | null) => Promise<T>): Promise<T> };
type StoreOptions = { db: M0Db; locks?: LockManagerLike };

export type WriterResult<T> = { mode: 'write'; value: T } | { mode: 'read-only' };
export type WriterLease = { mode: 'write'; release(): void; done: Promise<void> } | { mode: 'read-only' };

export function createM0Store(options: StoreOptions) {
  return {
    async save(snapshot: M0BookSnapshot): Promise<void> {
      await options.db.put({ ...snapshot, updatedAt: Date.now() });
    },
    async load(id: string): Promise<M0BookSnapshot | undefined> {
      const record = await options.db.get(id);
      if (!record) return undefined;
      return { id: record.id, file: record.file, cfi: record.cfi, style: record.style };
    },
    async remove(id: string): Promise<void> {
      await options.db.delete?.(id);
    },
    async withWriter<T>(task: () => Promise<T>): Promise<WriterResult<T>> {
      if (!options.locks) return { mode: 'read-only' };
      let acquired = false;
      const value = await options.locks.request('zen-read-m0-writer', { mode: 'exclusive', ifAvailable: true }, async lock => {
        if (!lock) return undefined;
        acquired = true;
        return task();
      });
      return acquired ? { mode: 'write', value: value as T } : { mode: 'read-only' };
    },
  };
}
export async function holdWriterLock(locks?: LockManagerLike): Promise<WriterLease> {
  if (!locks) return { mode: 'read-only' };
  let resolveAcquired: (acquired: boolean) => void = () => {};
  let rejectAcquired: (reason: unknown) => void = () => {};
  let resolveRelease: () => void = () => {};
  const acquired = new Promise<boolean>((resolve, reject) => { resolveAcquired = resolve; rejectAcquired = reject; });
  const released = new Promise<void>(resolve => { resolveRelease = resolve; });
  const done = Promise.resolve().then(() => locks.request('zen-read-m0-writer', { mode: 'exclusive', ifAvailable: true }, async lock => {
    if (!lock) { resolveAcquired(false); return; }
    resolveAcquired(true);
    await released;
  })).then(() => undefined);
  void done.catch(rejectAcquired);
  if (!await acquired) { await done; return { mode: 'read-only' }; }
  return { mode: 'write', release: resolveRelease, done };
}

function transactionResult<R>(database: IDBDatabase, mode: IDBTransactionMode, operation: (store: IDBObjectStore) => IDBRequest<R>): Promise<R> {
  const transaction = database.transaction('books', mode);
  const request = operation(transaction.objectStore('books'));
  return new Promise((resolve, reject) => {
    let result: R;
    request.onsuccess = () => { result = request.result; };
    request.onerror = () => reject(request.error ?? new Error('M0_IDB_REQUEST_FAILED'));
    transaction.oncomplete = () => resolve(result);
    transaction.onabort = () => reject(transaction.error ?? new Error('M0_IDB_TRANSACTION_ABORTED'));
  });
}

export function openM0Database(indexedDBLike: IDBFactory = indexedDB): Promise<M0Db> {
  return new Promise((resolve, reject) => {
    const request = indexedDBLike.open('zen-read-m0-demo', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('books', { keyPath: 'id' });
    request.onerror = () => reject(request.error ?? new Error('M0_IDB_OPEN_FAILED'));
    request.onsuccess = () => {
      const database = request.result;
      resolve({
        get: id => transactionResult<M0Record | undefined>(database, 'readonly', store => store.get(id)),
        put: record => transactionResult(database, 'readwrite', store => store.put(record)).then(() => undefined),
        delete: id => transactionResult(database, 'readwrite', store => store.delete(id)).then(() => undefined),
      });
    };
  });
}
