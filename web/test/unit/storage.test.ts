import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { afterEach, describe, expect, it } from 'vitest';
import { recordKey } from '@zen-read/sync-core/record';
import type { SyncStatus } from '../../src/domain/contracts';
import { project, type SyncRecord } from '../../src/domain/projection';
import { normalizeAccountInput } from '../../src/security/url';
import { acquireWriter, withLock, type LockManagerLike } from '../../src/storage/locks';
import { openDatabase, storageCode, SCHEMA_VERSION, type ZenDatabase } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';

const idle: SyncStatus = { phase: 'idle', error: null, detail: null, done: 0, total: 0 };
const A = 'a'.repeat(64), B = 'b'.repeat(64);
const rec = (kind: string, id: string, updatedAt: number, data?: Record<string, unknown>, deleted = false): SyncRecord => ({ kind, id, updatedAt, device: 'phone', deleted, ...(data ? { data } : {}) });
const book = (id: string, title = '书', at = 1): SyncRecord => rec('book', id, at, { title, author: '作者', format: 'EPUB', createdAt: at });
const note = (id: string, target: string, at: number, extra = {}): SyncRecord => rec('annotation', id, at, { book: target, type: 'HIGHLIGHT', cfi: 'epubcfi(/6/2!/4,/2,/4)', text: '引文', chapter: '一', color: 'F6C945', position: 0.1, createdAt: at, ...extra });
const remote = (...records: SyncRecord[]) => ({ records: new Map(records.map(item => [recordKey(item), item])), segments: ['1'.repeat(64)] });
const account = (username = 'reader', folder = '') => {
  const result = normalizeAccountInput({ baseURL: 'https://dav.example/files/', folder, username });
  if (!result.ok) throw new Error(result.code);
  return result.value;
};
const opened: ZenDatabase[] = [];
async function setup() {
  const options = { indexedDB: new IDBFactory(), IDBKeyRange };
  const db = await openDatabase('library', options); opened.push(db);
  let now = 1000, id = 0;
  const changes: string[] = [];
  const storage = new LibraryStorage(db, { clock: () => now, uuid: () => `id-${++id}`, notify: ws => changes.push(ws) });
  return { db, storage, options, changes, at: (value: number) => { now = value; } };
}
const none = new Set<string>();
const place = (fraction: number) => ({ cfi: `epubcfi(/6/2!/4/${Math.round(fraction * 100) * 2})`, fraction });
afterEach(() => { for (const db of opened.splice(0)) db.close(); });

describe('书架投影', () => {
  it('私密书及其标注不出现；隐藏标记不明确时按私密处理', () => {
    const visible = project(remote(book(A), book(B), note('n1', A, 1), note('n2', B, 1), rec('bookhidden', B, 2, { hidden: true })).records);
    expect(visible.books.map(item => item.hash)).toEqual([A]);
    expect(visible.annotations.map(item => item.uuid)).toEqual(['n1']);
    expect(project(remote(book(A), rec('bookhidden', A, 2, { hidden: 'later version' })).records).books).toEqual([]);
    expect(project(remote(book(A), rec('bookhidden', A, 2, { hidden: false })).records).books).toHaveLength(1);
  });
  it('同一处标注取较晚的，再取较大的ID；标签按标注归属，孤立标注不显示', () => {
    const { annotations } = project(remote(book(A), note('a', A, 5), note('c', A, 5), note('b', A, 4), note('x', B, 9), rec('annotationtags', 'c', 1, { tags: ['重点'] })).records);
    expect(annotations.map(item => [item.uuid, item.tags])).toEqual([['c', ['重点']]]);
  });
  it('分组路径遇到循环或缺失的上级会停下', () => {
    const { books } = project(remote(book(A), rec('bookgroup', A, 1, { group: 'g1' }), rec('group', 'g1', 1, { name: '科幻', createdAt: 1 }), rec('group', 'g2', 1, { name: '小说', createdAt: 1 }), rec('groupparent', 'g1', 1, { parent: 'g2' }), rec('groupparent', 'g2', 1, { parent: 'g1' })).records);
    expect(books[0]!.group).toBe('小说 / 科幻');
  });
});

describe('工作区存储', () => {
  it('本机书与账号互不可见，不同文件夹或用户名是不同账号；重复导入不覆盖', async () => {
    const { storage } = await setup();
    const local = await storage.localWorkspace();
    expect(await storage.localWorkspace()).toBe(local);
    const one = await storage.accountWorkspace(account()), two = await storage.accountWorkspace(account('reader', '书')), three = await storage.accountWorkspace(account('Reader'));
    expect(new Set([one, two, three]).size).toBe(3);
    const file = { hash: A, file: new Blob(['x']), title: '本机书', author: '', cover: null };
    expect(await storage.importLocal(local, file)).toBe(true);
    expect(await storage.importLocal(local, { ...file, title: '改名' })).toBe(false);
    await storage.applyRemote(one, remote(book(A, '云端书')), []);
    expect((await storage.snapshot(local, idle, none))!.books.map(item => [item.title, item.availability])).toEqual([['本机书', 'ready']]);
    expect((await storage.snapshot(one, idle, none))!.books.map(item => [item.title, item.availability])).toEqual([['云端书', 'remote']]);
    expect(await storage.blob(one, A, 'book')).toBeNull();
    await expect(storage.importLocal(one, file)).rejects.toThrow('NOT_LOCAL_WORKSPACE');
    await storage.writeProgress(local, A, place(0.5));
    expect(await storage.capturePending(local)).toEqual([]);
  });
  it('没有完整云端快照前不列书；密码没有落盘的地方', async () => {
    const { storage, db } = await setup();
    const ws = await storage.accountWorkspace(account());
    expect(await storage.snapshot(ws, idle, none)).toMatchObject({ books: [], policyReady: false, snapshotAt: null });
    expect(Object.keys((await db.workspaces.get(ws))!).sort()).toEqual(['baseURL', 'createdAt', 'device', 'folder', 'id', 'identityTuple', 'identityVersion', 'revision', 'type', 'username']);
  });
  it('往回读也能胜过云端：时钟总是越过已知版本，每次修改是新的不可变版本', async () => {
    const { storage, at } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A), rec('progress', A, 5000, { location: 'epubcfi(/6/8)', progress: 0.9 })), []);
    at(2000);
    expect((await storage.writeProgress(ws, A, place(0.2))).updatedAt).toBe(5001);
    expect((await storage.writeProgress(ws, A, place(0.1))).updatedAt).toBe(5002);
    const pending = await storage.capturePending(ws);
    expect(pending.map(item => item.record.data!.progress).sort()).toEqual([0.1, 0.2]);
    const shown = (await storage.snapshot(ws, idle, none))!;
    expect(shown.books[0]).toMatchObject({ progress: 0.1, readAt: 5002 });
    expect(shown.pending).toBe(1);
  });
  it('只清掉被云端覆盖的确切版本，确认期间的新编辑 S′ 保留', async () => {
    const { storage } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A)), []);
    const first = await storage.writeProgress(ws, A, place(0.3));
    const captured = await storage.capturePending(ws);
    const second = await storage.writeProgress(ws, A, place(0.4));
    await storage.confirmPublished(ws, { digest: '2'.repeat(64), records: [first] }, captured);
    expect((await storage.capturePending(ws)).map(item => item.record)).toEqual([second]);
    const shown = (await storage.snapshot(ws, idle, none))!;
    expect(shown.books[0]!.progress).toBe(0.4);
    expect(shown.pending).toBe(1);
    // A complete read that already contains S' removes it too.
    await storage.applyRemote(ws, remote(book(A), second), await storage.capturePending(ws));
    expect(await storage.capturePending(ws)).toEqual([]);
  });
  it('载荷被改过的同名版本不会被清掉', async () => {
    const { storage, db } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A)), []);
    const written = await storage.writeProgress(ws, A, place(0.3));
    const captured = await storage.capturePending(ws);
    await db.pending.put({ ...captured[0]!, record: { ...written, updatedAt: written.updatedAt + 9 } });
    await storage.confirmPublished(ws, { digest: '2'.repeat(64), records: [written] }, captured);
    expect(await storage.capturePending(ws)).toHaveLength(1);
  });
  it('应用云端快照时本机刚写的位置不会被旧数据盖掉', async () => {
    const { storage } = await setup();
    const ws = await storage.accountWorkspace(account());
    const old = rec('progress', A, 10, { location: 'epubcfi(/6/2)', progress: 0.1 });
    await storage.applyRemote(ws, remote(book(A), old), []);
    await storage.writeProgress(ws, A, place(0.6));
    await storage.applyRemote(ws, remote(book(A), old), []);
    expect((await storage.snapshot(ws, idle, none))!.books[0]!.progress).toBe(0.6);
  });
  it('缓存过的书后来被设为私密：立即撤下、删文件，待同步记录留着但不发布', async () => {
    const { storage } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A), note('n', A, 1)), []);
    await storage.putBlob(ws, { hash: A, variant: 'book', blob: new Blob(['x']), digest: A });
    await storage.writeProgress(ws, A, place(0.5));
    const captured = await storage.capturePending(ws);
    expect(await storage.publishable(ws, captured)).toHaveLength(1);
    const result = await storage.applyRemote(ws, remote(book(A), note('n', A, 1), rec('bookhidden', A, 2, { hidden: true })), captured);
    expect(result.withdrawn).toEqual([A]);
    expect((await storage.snapshot(ws, idle, none))!.books).toEqual([]);
    expect(await storage.annotations(ws)).toEqual([]);
    expect(await storage.blob(ws, A, 'book')).toBeNull();
    expect(await storage.capturePending(ws)).toHaveLength(1);
    expect(await storage.publishable(ws, captured)).toEqual([]);
    await expect(storage.putBlob(ws, { hash: A, variant: 'book', blob: new Blob(['x']), digest: A })).rejects.toThrow('BOOK_NOT_AVAILABLE');
    await expect(storage.writeProgress(ws, A, place(0.6))).rejects.toThrow('BOOK_NOT_AVAILABLE');
  });
  it('换账号后的旧结果在事务里被拒绝，什么也没改', async () => {
    const { storage } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A)), []);
    const stale = () => { throw new Error('CANCELLED'); };
    await expect(storage.applyRemote(ws, remote(book(B)), [], stale)).rejects.toThrow('CANCELLED');
    expect((await storage.snapshot(ws, idle, none))!.books.map(item => item.hash)).toEqual([A]);
  });
  it('中途失败整个事务回滚', async () => {
    const { storage, db } = await setup();
    const ws = await storage.accountWorkspace(account());
    await storage.applyRemote(ws, remote(book(A)), []);
    const failing = () => { throw new DOMException('full', 'QuotaExceededError'); };
    db.syncHeads.hook('creating', failing); db.syncHeads.hook('updating', failing);
    const error = await storage.applyRemote(ws, remote(book(B)), []).catch((reason: unknown) => reason);
    expect(storageCode(error)).toBe('QUOTA_EXCEEDED');
    expect((await storage.snapshot(ws, idle, none))!.books.map(item => item.hash)).toEqual([A]);
  });
  it('清除一个账号不影响其他工作区', async () => {
    const { storage, db, at } = await setup();
    const local = await storage.localWorkspace(), ws = await storage.accountWorkspace(account());
    expect((await storage.workspaces()).map(item => item.label)).toEqual(['本机', 'dav.example']);
    at(2000);
    const other = await storage.accountWorkspace(account('second'));
    expect((await storage.workspaces()).map(item => item.label)).toEqual(['本机', 'dav.example (reader)', 'dav.example (second)']);
    await storage.clearWorkspace(other);
    await storage.importLocal(local, { hash: A, file: new Blob(['x']), title: '本机书', author: '', cover: null });
    await storage.applyRemote(ws, remote(book(A)), []);
    await storage.writeProgress(ws, A, place(0.5));
    await storage.clearWorkspace(ws);
    for (const table of db.tables) if (table.name !== 'workspaces') expect(await table.filter(item => item.ws === ws).count()).toBe(0);
    expect((await storage.workspaces()).map(item => item.id)).toEqual([local]);
    expect((await storage.snapshot(local, idle, none))!.books).toHaveLength(1);
  });
  it('拒绝打开较新版本的库，数据保持原样', async () => {
    const options = { indexedDB: new IDBFactory(), IDBKeyRange };
    await new Promise<void>((resolve, reject) => {
      const request = options.indexedDB.open('newer', (SCHEMA_VERSION + 1) * 10);
      request.onupgradeneeded = () => { request.result.createObjectStore('future').put('kept', 'k'); };
      request.onsuccess = () => { request.result.close(); resolve(); };
      request.onerror = () => reject(request.error);
    });
    await expect(openDatabase('newer', options)).rejects.toThrow('DATABASE_NEWER');
    const kept = await new Promise(resolve => { const request = options.indexedDB.open('newer'); request.onsuccess = () => { expect(request.result.version).toBe((SCHEMA_VERSION + 1) * 10); expect([...request.result.objectStoreNames]).toEqual(['future']); const read = request.result.transaction('future').objectStore('future').get('k'); read.onsuccess = () => { request.result.close(); resolve(read.result); }; }; });
    expect(kept).toBe('kept');
  });
});

describe('写入锁', () => {
  const manager = (): LockManagerLike => {
    const held = new Set<string>();
    return { async request(name, _options, callback) { if (held.has(name)) return callback(null); held.add(name); try { return await callback({}); } finally { held.delete(name); } } };
  };
  it('同一本书只有一个写者，另一本不受影响，释放后可再取得', async () => {
    const locks = manager();
    const first = (await acquireWriter(locks, 'w', A))!;
    expect(first.active).toBe(true);
    expect(await acquireWriter(locks, 'w', A)).toBeNull();
    const other = (await acquireWriter(locks, 'w', B))!;
    await first.release();
    expect(first.active).toBe(false);
    expect(await acquireWriter(locks, 'w', A)).not.toBeNull();
    await other.release();
  });
  it('没有 Web Locks 一律只读', async () => {
    expect(await acquireWriter(undefined, 'w', A)).toBeNull();
    expect(await withLock(undefined, 'x', async () => 1)).toBeNull();
  });
});
