import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { afterEach, describe, expect, it } from 'vitest';
import { recordKey } from '@zen-read/sync-core/record';
import type { MarkDraft, SyncStatus } from '../../src/domain/contracts';
import type { SyncRecord } from '../../src/domain/projection';
import { normalizeAccountInput } from '../../src/security/url';
import { openDatabase, type ZenDatabase } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';
import { WRITABLE } from '../../src/sync/writable-kinds';

const idle: SyncStatus = { phase: 'idle', error: null, detail: null, done: 0, total: 0 };
const A = 'a'.repeat(64), B = 'b'.repeat(64), CFI = 'epubcfi(/6/2!/4,/2,/4)';
const rec = (kind: string, id: string, updatedAt: number, data?: Record<string, unknown>, deleted = false): SyncRecord => ({ kind, id, updatedAt, device: 'phone', deleted, ...(data ? { data } : {}) });
const book = (id: string): SyncRecord => rec('book', id, 1, { title: '书', author: '', format: 'EPUB', createdAt: 1 });
const phoneNote = (id: string, at: number, extra = {}): SyncRecord => rec('annotation', id, at, { book: A, type: 'HIGHLIGHT', cfi: CFI, text: '引文', chapter: '一', color: 'F6C945', position: 0.1, createdAt: at, ...extra });
const remote = (...records: SyncRecord[]) => ({ records: new Map(records.map(item => [recordKey(item), item])), segments: ['1'.repeat(64)] });
const draft = (extra: Partial<MarkDraft> = {}): MarkDraft => ({ type: 'highlight', cfi: CFI, text: '引文', chapter: '一', color: 'F6C945', position: 0.123456, ...extra });
const opened: ZenDatabase[] = [];
async function setup() {
  const db = await openDatabase('library', { indexedDB: new IDBFactory(), IDBKeyRange }); opened.push(db);
  let now = 1000, id = 0;
  const storage = new LibraryStorage(db, { clock: () => now, uuid: () => `00000000-0000-4000-8000-${String(++id).padStart(12, '0')}` });
  const account = normalizeAccountInput({ baseURL: 'https://dav.example/', folder: '', username: 'reader' });
  if (!account.ok) throw new Error(account.code);
  const ws = await storage.accountWorkspace(account.value), local = await storage.localWorkspace();
  await storage.applyRemote(ws, remote(book(A), book(B)), []);
  await storage.importLocal(local, { hash: A, file: new Blob(['x']), title: '本机书', author: '', cover: null });
  return { db, storage, ws, local, at: (value: number) => { now = value; } };
}
const pendingOf = async (storage: LibraryStorage, ws: string): Promise<SyncRecord[]> => (await storage.capturePending(ws)).map(item => item.record);
afterEach(() => { for (const db of opened.splice(0)) db.close(); });

describe('写标注', () => {
  it('写出的记录和手机的字段一致，没有会话 ID；空笔记不写字段；标签不可写', async () => {
    const { storage, ws, db } = await setup();
    const mark = await storage.writeMark(ws, A, draft({ note: '  ' }));
    const [record] = await pendingOf(storage, ws);
    expect(record).toMatchObject({ kind: 'annotation', id: mark.uuid, updatedAt: 1000, deleted: false });
    expect(record!.data).toEqual({ book: A, type: 'HIGHLIGHT', cfi: CFI, text: '引文', chapter: '一', color: 'F6C945', position: 0.1235, createdAt: 1000 });
    expect(await storage.annotations(ws, A)).toEqual([mark]);
    expect((await db.pending.toArray())[0]).toMatchObject({ book: A });
    expect(WRITABLE.has('annotation')).toBe(true);
    expect(WRITABLE.has('annotationtags')).toBe(false);
  });
  it('同一段再标一次是改样式，保留笔记和 ID；书签与划线互不影响', async () => {
    const { storage, ws } = await setup();
    const first = await storage.writeMark(ws, A, draft({ note: '想法' }));
    const second = await storage.writeMark(ws, A, draft({ type: 'underline', color: '62B0F0' }));
    expect(second).toMatchObject({ uuid: first.uuid, type: 'underline', color: '62B0F0', note: '想法', updatedAt: 1001 });
    await storage.writeMark(ws, A, draft({ type: 'bookmark' }));
    expect((await storage.annotations(ws, A)).map(item => item.type).sort()).toEqual(['bookmark', 'underline']);
  });
  it('修改总是晚于已知版本并保留标签；没有变化就不产生新版本', async () => {
    const { storage, ws } = await setup();
    await storage.applyRemote(ws, remote(book(A), phoneNote('n1', 9000, { note: '手机写的', future: 1 }), rec('annotationtags', 'n1', 9000, { tags: ['重点'] })), []);
    const changed = await storage.changeMark(ws, A, 'n1', { note: '网页改的' });
    expect(changed).toMatchObject({ note: '网页改的', tags: ['重点'], updatedAt: 9001 });
    await storage.changeMark(ws, A, 'n1', { note: ' 网页改的 ' });
    expect(await pendingOf(storage, ws)).toHaveLength(1);
    expect((await storage.changeMark(ws, A, 'n1', { note: '' })).note).toBe('');
    expect((await pendingOf(storage, ws)).at(-1)!.data).not.toHaveProperty('note');
  });
  it('换样式撞上同一段的另一条时拒绝，两条都不动', async () => {
    const { storage, ws } = await setup();
    await storage.applyRemote(ws, remote(book(A), phoneNote('n1', 1), phoneNote('n2', 1, { type: 'UNDERLINE', note: '别丢' })), []);
    await expect(storage.changeMark(ws, A, 'n1', { type: 'underline' })).rejects.toThrow('PASSAGE_TAKEN');
    expect(await storage.annotations(ws, A)).toHaveLength(2);
    expect(await pendingOf(storage, ws)).toEqual([]);
  });
  it('过长的笔记、无效的位置、不属于这本书的标注都不写入', async () => {
    const { storage, ws } = await setup();
    const mark = await storage.writeMark(ws, A, draft());
    await expect(storage.changeMark(ws, A, mark.uuid, { note: '字'.repeat(70_000) })).rejects.toThrow('NOTE_TOO_LONG');
    await expect(storage.writeMark(ws, A, draft({ cfi: 'x' }))).rejects.toThrow('INVALID_MARK');
    await expect(storage.writeMark(ws, A, draft({ cfi: 'epubcfi(/6/8)', position: NaN }))).rejects.toThrow('INVALID_MARK');
    await expect(storage.changeMark(ws, B, mark.uuid, { note: 'x' })).rejects.toThrow('MARK_GONE');
    await storage.removeMarks(ws, B, [mark.uuid]);
    expect(await storage.annotations(ws, A)).toHaveLength(1);
    expect(await pendingOf(storage, ws)).toHaveLength(1);
  });
});

describe('删除、去重与私密', () => {
  it('账号里删除是墓碑，手机更晚的修改也不能复活；重新标注得到新 ID', async () => {
    const { storage, ws } = await setup();
    await storage.applyRemote(ws, remote(book(A), phoneNote('n1', 9000)), []);
    await storage.removeMarks(ws, A, ['n1', 'n1', 'unknown']);
    expect(await pendingOf(storage, ws)).toEqual([{ kind: 'annotation', id: 'n1', updatedAt: 9001, device: expect.any(String), deleted: true }]);
    await storage.applyRemote(ws, remote(book(A), phoneNote('n1', 99_000, { note: '更晚' })), []);
    expect(await storage.annotations(ws, A)).toEqual([]);
    await expect(storage.changeMark(ws, A, 'n1', { note: 'x' })).rejects.toThrow('MARK_GONE');
    expect((await storage.writeMark(ws, A, draft())).uuid).not.toBe('n1');
  });
  it('本机书库直接删除，不留记录也没有待同步；删书连标注一起删', async () => {
    const { storage, local, db } = await setup();
    const mark = await storage.writeMark(local, A, draft());
    await storage.removeMarks(local, A, [mark.uuid]);
    expect((await db.localRecords.where('ws').equals(local).toArray()).map(item => item.kind)).toEqual(['book']);
    await storage.writeMark(local, A, draft());
    await storage.removeLocal(local, A);
    expect(await db.localRecords.where('ws').equals(local).count()).toBe(0);
    expect(await db.annotations.where('ws').equals(local).count()).toBe(0);
    expect(await db.pending.count()).toBe(0);
  });
  it('两台设备标了同一段：较晚的留下，另一条写成墓碑并只写一次', async () => {
    const { storage, ws } = await setup();
    const both = remote(book(A), phoneNote('n1', 5), phoneNote('n2', 6));
    await storage.applyRemote(ws, both, []);
    expect((await storage.annotations(ws, A)).map(item => item.uuid)).toEqual(['n2']);
    expect(await pendingOf(storage, ws)).toMatchObject([{ id: 'n1', deleted: true }]);
    await storage.applyRemote(ws, both, []);
    expect(await pendingOf(storage, ws)).toHaveLength(1);
  });
  it('标签比标注先到也能对上', async () => {
    const { storage, ws } = await setup();
    const tags = rec('annotationtags', 'n1', 1, { tags: ['重点'] });
    await storage.applyRemote(ws, remote(book(A), tags), []);
    expect(await storage.annotations(ws, A)).toEqual([]);
    await storage.applyRemote(ws, remote(book(A), tags, phoneNote('n1', 2)), []);
    expect((await storage.annotations(ws, A))[0]!.tags).toEqual(['重点']);
  });
  it('书变成私密后，它的标注和删除记录都不发布，也不计入待同步', async () => {
    const { storage, ws } = await setup();
    const one = await storage.writeMark(ws, A, draft());
    await storage.writeMark(ws, A, draft({ cfi: 'epubcfi(/6/4!/4,/2,/4)' }));
    await storage.removeMarks(ws, A, [one.uuid]);
    expect((await storage.snapshot(ws, idle, new Set()))!.pending).toBe(2);
    await storage.applyRemote(ws, remote(book(A), book(B), rec('bookhidden', A, 2, { hidden: true })), []);
    expect((await storage.snapshot(ws, idle, new Set()))!.pending).toBe(0);
    expect(await storage.publishable(ws, await storage.capturePending(ws))).toEqual([]);
    await expect(storage.writeMark(ws, A, draft())).rejects.toThrow('BOOK_NOT_AVAILABLE');
  });
});
