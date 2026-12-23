import { createHash } from 'node:crypto';
import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { afterEach, describe, expect, it } from 'vitest';
import { recordKey } from '@zen-read/sync-core/record';
import { createBackup, readBackup } from '../../src/domain/backup';
import type { AnnotationView, SyncStatus } from '../../src/domain/contracts';
import { fileName, markdown } from '../../src/domain/export';
import type { SyncRecord } from '../../src/domain/projection';
import { crc32, openZip, writeZip } from '../../src/domain/zip';
import { normalizeAccountInput } from '../../src/security/url';
import { openDatabase, type ZenDatabase } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';

const idle: SyncStatus = { phase: 'idle', error: null, detail: null, done: 0, total: 0 };
const sha = (bytes: string | Uint8Array): string => createHash('sha256').update(bytes).digest('hex');
const BOOK = 'public book', A = sha(BOOK), SECRET = sha('secret book'), LOST = 'c'.repeat(64);
const PNG = Uint8Array.of(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1);
const rec = (kind: string, id: string, updatedAt: number, data?: Record<string, unknown>, deleted = false): SyncRecord => ({ kind, id, updatedAt, device: 'phone', deleted, ...(data ? { data } : {}) });
const book = (id: string, title: string): SyncRecord => rec('book', id, 1, { title, author: '作者', format: 'EPUB', createdAt: 1 });
const note = (id: string, target: string, at: number, extra = {}): SyncRecord => rec('annotation', id, at, { book: target, type: 'HIGHLIGHT', cfi: `epubcfi(/6/2!/4,/2,/${at * 2})`, text: '引文', chapter: '一', color: 'F6C945', position: 0.1, createdAt: at, ...extra });
const remote = (...records: SyncRecord[]) => ({ records: new Map(records.map(item => [recordKey(item), item])), segments: ['1'.repeat(64)] });
const opened: ZenDatabase[] = [];
async function setup() {
  const db = await openDatabase('library', { indexedDB: new IDBFactory(), IDBKeyRange }); opened.push(db);
  let now = 1000;
  const storage = new LibraryStorage(db, { clock: () => ++now });
  const connect = (): Promise<string> => { const account = normalizeAccountInput({ baseURL: 'https://dav.example/', folder: '', username: 'private-user' }); if (!account.ok) throw new Error(account.code); return storage.accountWorkspace(account.value); };
  const save = async (ws: string, includeBooks = true): Promise<Blob> => createBackup(await storage.contents(ws), { includeBooks, build: 'test', now: 5000 });
  const load = async (file: Blob): Promise<string> => { const backup = await readBackup(file, async () => {}); return storage.addBackup(backup.origin, backup.contents, backup.files); };
  const titles = async (ws: string) => (await storage.snapshot(ws, idle, new Set()))!.books.map(item => [item.title, item.availability]);
  return { db, storage, connect, save, load, titles };
}
const draft = { type: 'highlight', cfi: 'epubcfi(/6/4!/4,/2,/4)', text: '网页引文', chapter: '二', color: 'F6C945', position: 0.5, note: '网页笔记' } as const;
const everything = [book(A, '公开书'), book(SECRET, '绝密书名'), rec('bookhidden', SECRET, 2, { hidden: true }), note('n1', A, 1), note('n2', SECRET, 2, { text: '绝密引文' }), rec('annotationtags', 'n1', 1, { tags: ['重点'] }), rec('annotationtags', 'n2', 1, { tags: ['绝密标签'] }),
  rec('group', 'g1', 1, { name: '科幻', createdAt: 1 }), rec('group', 'g2', 1, { name: '绝密分组', createdAt: 1 }), rec('bookgroup', A, 1, { group: 'g1' }), rec('bookgroup', SECRET, 1, { group: 'g2' }), rec('futurekind', 'x', 1, { anything: '绝密未知' })];
afterEach(() => { for (const db of opened.splice(0)) db.close(); });

describe('Markdown', () => {
  const mark = (extra: Partial<AnnotationView>): AnnotationView => ({ uuid: 'u-1', book: A, type: 'highlight', cfi: 'epubcfi(/6/2)', text: '引文', chapter: '一', color: 'F6C945', note: '', position: 0.1, createdAt: 1, updatedAt: 1, tags: [], ...extra });
  it('按位置排列，跳过书签，带章节、标签和不显示的位置；不含 ID', () => {
    const text = markdown({ title: '书名', author: '作者' }, [mark({ position: 0.5, chapter: '二', text: '第一行\n\n第二行', tags: ['读书 笔记'] }), mark({ note: '想法' }), mark({ type: 'bookmark', text: '书签' })]);
    expect(text).toBe('# 书名\n\n作者\n\n## 一\n\n> 引文\n\n想法\n\n<!-- epubcfi(/6/2) -->\n\n## 二\n\n> 第一行\n>\n> 第二行\n\n#读书-笔记\n\n<!-- epubcfi(/6/2) -->\n');
  });
  it('书里的文字不会变成格式、链接或 HTML；笔记保留自己的 Markdown', () => {
    const text = markdown({ title: '# <b>书', author: '' }, [mark({ text: '<img src=x onerror=alert(1)> [链接](javascript:1) **粗**\n1. 项', note: '**我的重点** <script>1</script> 2 < 3', cfi: 'epubcfi(/6/2[a--><script>])', chapter: '' })]);
    expect(text).toContain('# \\# \\<b\\>书');
    expect(text).toContain('> \\<img src=x onerror=alert(1)\\> \\[链接\\](javascript:1) \\*\\*粗\\*\\*\n> 1\\. 项');
    expect(text).toContain('**我的重点** \\<script>1\\</script> 2 < 3');
    expect(text).toContain('## —');
    expect(text.match(/-->/g)).toHaveLength(1);
  });
  it('文件名去掉系统不接受的字符', () => {
    expect(fileName('a/b:c?')).toBe('a b c.md'); expect(fileName('///')).toBe('notes.md'); expect(fileName('长'.repeat(100))).toBe(`${'长'.repeat(80)}.md`);
  });
});

describe('ZIP', () => {
  it('写出的文件读得回来；校验和正确；坏容器被拒绝', async () => {
    expect(crc32(new TextEncoder().encode('123456789'))).toBe(0xcbf43926);
    const data = new Blob(['hello']), file = writeZip([{ name: 'a.txt', data, crc: 1 }, { name: 'b/c', data: new Blob([]), crc: 0 }]);
    const zip = await openZip(file, 'BAD');
    expect(new TextDecoder().decode(await zip.read('a.txt', 10))).toBe('hello');
    await expect(zip.read('a.txt', 4)).rejects.toThrow('BAD');
    await expect(zip.read('missing', 4)).rejects.toThrow('BAD');
    await expect(openZip(new Blob(['not a zip']), 'BAD')).rejects.toThrow('BAD');
  });
});

describe('备份与恢复', () => {
  it('只含公开的书和它的内容；私密书、未知类型、用户名都不在文件里', async () => {
    const { storage, connect, save } = await setup(), ws = await connect();
    await storage.applyRemote(ws, remote(...everything), []);
    const file = await save(ws), text = await file.text();
    for (const secret of ['绝密', SECRET, 'private-user', 'futurekind', 'bookhidden']) expect(text).not.toContain(secret);
    for (const shown of ['公开书', '重点', '科幻']) expect(text).toContain(shown);
    const manifest = JSON.parse(new TextDecoder().decode(await (await openZip(file, 'BAD')).read('manifest.json', 1e6))) as { counts: unknown; excluded: string[] };
    expect(manifest.counts).toEqual({ books: 1, annotations: 1, unsynced: 0 });
    expect(manifest.excluded).toContain('private-books');
  });
  it('恢复成单独的只读书库，原书库不变；没有文件的书标明，再次备份被拒绝', async () => {
    const { storage, save, load, titles, db } = await setup(), local = await storage.localWorkspace();
    await storage.importLocal(local, { hash: A, file: new Blob([BOOK]), title: '本机书', author: '', cover: new Blob([PNG]) });
    const mark = await storage.writeMark(local, A, draft);
    const before = JSON.stringify(await db.localRecords.where('ws').equals(local).toArray());
    const full = await load(await save(local)), slim = await load(await save(local, false));
    expect(await titles(full)).toEqual([['本机书', 'ready']]);
    expect(await titles(slim)).toEqual([['本机书', 'absent']]);
    expect(await (await storage.blob(full, A, 'book'))!.text()).toBe(BOOK);
    expect((await storage.blob(full, A, 'cover'))!.type).toBe('image/png');
    expect(await storage.annotations(full)).toEqual([mark]);
    expect(JSON.stringify(await db.localRecords.where('ws').equals(local).toArray())).toBe(before);
    await expect(storage.writeMark(full, A, draft)).rejects.toThrow('BOOK_NOT_AVAILABLE');
    await expect(storage.writeProgress(full, A, { cfi: 'epubcfi(/6/2)', fraction: 0 })).rejects.toThrow('BOOK_NOT_AVAILABLE');
    await expect(save(full)).rejects.toThrow('WRONG_LIBRARY');
    expect((await storage.workspaces()).map(item => item.type)).toEqual(['local', 'backup', 'backup']);
  });
  it('合并回本机：清空后全部回来；较新的保留；没有文件的书不合并', async () => {
    const { storage, save, load, titles, db } = await setup(), local = await storage.localWorkspace();
    const add = () => storage.importLocal(local, { hash: A, file: new Blob([BOOK]), title: '本机书', author: '', cover: null });
    await add();
    const mark = await storage.writeMark(local, A, draft);
    const full = await load(await save(local)), slim = await load(await save(local, false));
    await storage.changeMark(local, A, mark.uuid, { note: '后来改的' });
    expect(await storage.mergeBackup(full, local)).toEqual({ changed: 0, withoutFile: 0 });
    expect((await storage.annotations(local))[0]!.note).toBe('后来改的');
    await storage.removeLocal(local, A);
    expect(await storage.mergeBackup(slim, local)).toEqual({ changed: 0, withoutFile: 1 });
    expect(await titles(local)).toEqual([]);
    expect(await storage.mergeBackup(full, local)).toEqual({ changed: 2, withoutFile: 0 });
    expect(await titles(local)).toEqual([['本机书', 'ready']]);
    expect((await storage.annotations(local))[0]!.note).toBe('网页笔记');
    expect(await db.pending.count()).toBe(0);
  });
  it('合并回账号：只补没同步的修改和删除，云端更新的不动，别的账号不能合并', async () => {
    const { storage, connect, save, load } = await setup(), ws = await connect(), cloud = remote(...everything, note('n3', A, 3));
    await storage.applyRemote(ws, cloud, []);
    const mark = await storage.writeMark(ws, A, draft);
    await storage.changeMark(ws, A, 'n1', { note: '没同步的' });
    await storage.removeMarks(ws, A, ['n3']);
    const backup = await load(await save(ws, false));
    expect((await storage.snapshot(backup, idle, new Set()))!.pending).toBe(3);
    await storage.clearWorkspace(ws);
    await expect(storage.mergeBackup(backup, ws)).rejects.toThrow('WRONG_LIBRARY');
    await expect(storage.mergeBackup(backup, await storage.localWorkspace())).rejects.toThrow('WRONG_LIBRARY');
    expect(await connect()).toBe(ws);
    await storage.applyRemote(ws, remote(...everything, note('n3', A, 3), note('n1', A, 999_999, { note: '手机更新的' })), []);
    expect(await storage.mergeBackup(backup, ws)).toEqual({ changed: 2, withoutFile: 0 });
    expect((await storage.capturePending(ws)).map(item => [item.id, item.record.deleted]).sort()).toEqual([[mark.uuid, false], ['n3', true]].sort());
    expect((await storage.annotations(ws, A)).map(item => item.note).sort()).toEqual(['手机更新的', '网页笔记'].sort());
    expect(await storage.mergeBackup(backup, ws)).toEqual({ changed: 0, withoutFile: 0 });
  });
  it('损坏、较新、不相关或内容不合规的文件都拒绝，什么也不写', async () => {
    const { storage, save, db } = await setup(), local = await storage.localWorkspace();
    await storage.importLocal(local, { hash: A, file: new Blob([BOOK]), title: '本机书', author: '', cover: null });
    const good = await save(local), zip = await openZip(good, 'BAD'), decode = (bytes: Uint8Array) => JSON.parse(new TextDecoder().decode(bytes)) as Record<string, any>;
    const manifest = decode(await zip.read('manifest.json', 1e6)), records = decode(await zip.read('records.json', 1e6));
    const make = (change: { manifest?: object; records?: unknown; book?: string }, resign = true): Blob => {
      const recordText = JSON.stringify(change.records ?? records), bookText = change.book ?? BOOK;
      const files = (manifest.files as { name: string; sha256: string }[]).map(item => resign ? { ...item, sha256: sha(item.name === 'records.json' ? recordText : bookText) } : item);
      return writeZip([{ name: 'manifest.json', data: new Blob([JSON.stringify({ ...manifest, files, ...change.manifest })]), crc: 0 }, { name: 'records.json', data: new Blob([recordText]), crc: 0 }, { name: `books/${A}.epub`, data: new Blob([bookText]), crc: 0 }]);
    };
    const attempt = (file: Blob) => readBackup(file, async () => {});
    await expect(attempt(make({}))).resolves.toBeTruthy();
    await expect(attempt(new Blob(['x']))).rejects.toThrow('NOT_BACKUP');
    await expect(attempt(make({ manifest: { format: 'other' } }))).rejects.toThrow('NOT_BACKUP');
    await expect(attempt(make({ manifest: { version: 2 } }))).rejects.toThrow('BACKUP_NEWER');
    await expect(attempt(good.slice(0, good.size - 40))).rejects.toThrow('NOT_BACKUP');
    await expect(attempt(make({ records: { ...records, extra: 1 } }, false))).rejects.toThrow('BACKUP_DAMAGED');
    await expect(attempt(make({ book: 'other book' }))).rejects.toThrow('BACKUP_DAMAGED');
    await expect(attempt(make({ manifest: { library: { id: 'account:../x', label: '' } } }))).rejects.toThrow('BACKUP_DAMAGED');
    for (const record of [rec('bookhidden', A, 2, { hidden: false }), rec('futurekind', 'x', 1, {}), note('n', LOST, 1), { kind: 'annotation' }])
      await expect(attempt(make({ records: { ...records, records: [...records.records, record] } }))).rejects.toThrow('BACKUP_DAMAGED');
    await expect(attempt(make({ records: { ...records, unsynced: [{ book: A, record: book(A, '改名') }] } }))).rejects.toThrow('BACKUP_DAMAGED');
    expect(await db.workspaces.count()).toBe(1);
  });
});
