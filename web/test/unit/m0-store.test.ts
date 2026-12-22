import { describe, expect, it, vi } from 'vitest';
import { createM0Store, holdWriterLock, openM0Database, type LockManagerLike, type M0BookSnapshot } from '../../app/m0-store';
import { IDBFactory, IDBObjectStore } from 'fake-indexeddb';

describe('M0演示存储（非T06业务store）', () => {
  it('保存并读取File快照与位置，不写入秘密字段', async () => {
    const db = { get: vi.fn(), put: vi.fn(), delete: vi.fn() };
    const store = createM0Store({ db: db as never });
    const snapshot: M0BookSnapshot = { id: 'demo', file: new File(['epub'], 'demo.epub', { type: 'application/epub+zip' }), cfi: 'epubcfi(/6/2)', style: { fontSize: 18, lineHeight: 1.5, theme: 'paper', desktopPageInput: true, allowScript: false } };
    await store.save(snapshot);
    expect(db.put).toHaveBeenCalledWith(expect.objectContaining({ id: 'demo', file: snapshot.file, cfi: snapshot.cfi }));
    expect(db.put.mock.calls[0][0]).not.toHaveProperty('token');
    expect(db.put.mock.calls[0][0]).not.toHaveProperty('password');
  });

  it('无Web Locks时只读，不伪造锁', async () => {
    const store = createM0Store({ db: {} as never, locks: undefined });
    const result = await store.withWriter(async () => 'write');
    expect(result).toEqual({ mode: 'read-only' });
  });
  it('锁成功且任务返回void时仍报告write', async () => {
    const store = createM0Store({ db: {} as never, locks: { request: async (_name, _options, callback) => callback({}) } });
    await expect(store.withWriter(async () => undefined)).resolves.toEqual({ mode: 'write', value: undefined });
  });
  it('IDB request成功后transaction abort不能冒充保存成功', async () => {
    const database = await openM0Database(new IDBFactory());
    const original = IDBObjectStore.prototype.put;
    const intercept = vi.spyOn(IDBObjectStore.prototype, 'put').mockImplementation(function (this: IDBObjectStore, ...args: Parameters<IDBObjectStore['put']>) {
      const request = original.apply(this, args);
      request.addEventListener('success', () => this.transaction.abort(), { once: true });
      return request;
    });
    try {
      await expect(database.put({ id: 'demo', file: new File(['epub'], 'demo.epub'), cfi: null, style: { fontSize: 18, lineHeight: 1.5, theme: 'paper', desktopPageInput: true, allowScript: false }, updatedAt: 1 })).rejects.toThrow('M0_IDB_TRANSACTION_ABORTED');
      await expect(database.get('demo')).resolves.toBeUndefined();
    } finally { intercept.mockRestore(); }
  });

  it('持有式writer lease未释放前拒绝第二个writer，释放后可获得', async () => {
    let held = false;
    const locks: LockManagerLike = {
      async request(_name, _options, callback) {
        if (held) return callback(null);
        held = true;
        try { return await callback({}); } finally { held = false; }
      },
    };
    const first = await holdWriterLock(locks);
    expect(first.mode).toBe('write');
    await expect(holdWriterLock(locks)).resolves.toEqual({ mode: 'read-only' });
    if (first.mode === 'write') { first.release(); await first.done; }
    const next = await holdWriterLock(locks);
    expect(next.mode).toBe('write');
    if (next.mode === 'write') { next.release(); await next.done; }
  });
  it('LockManager在callback前reject时传播错误而非永久等待', async () => {
    const locks: LockManagerLike = { request: async () => { throw new Error('LOCK_POLICY_DENIED'); } };
    await expect(holdWriterLock(locks)).rejects.toThrow('LOCK_POLICY_DENIED');
  });
});
