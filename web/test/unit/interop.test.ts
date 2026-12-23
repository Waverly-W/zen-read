// Contract with the app's sync engine, like `cli/test/interop.test.js`: the web client reads what
// the app wrote and publishes `fixtures/interop/<digest>.json`; `WebInteropTest.kt` syncs a device
// from both. After an intended change run this with ZENREAD_UPDATE_FIXTURES=1, then the app's test.
import { createHash } from 'node:crypto';
import { mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { expect, it } from 'vitest';
import type { Outcome, WriterToken } from '../../src/domain/contracts';
import type { LockManagerLike } from '../../src/storage/locks';
import { openDatabase } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';
import { LibraryClient } from '../../src/sync/client';

const APP = fileURLToPath(new URL('../../../cli/test/fixtures/interop/', import.meta.url)), OURS = fileURLToPath(new URL('../fixtures/interop/', import.meta.url));
const BOOK = 'c6142cdbbd05b7f761a73a0e6e74bcf2fa20e936985f036e0279faf6016f0104', NOTE = '92a570bd-d404-4131-9096-2a3a54caab58';
const locks: LockManagerLike = { request: async (_name, _options, callback) => callback({}) };

it('读得懂手机写的标注，写出的分段与手机测试用的一致', async () => {
  const cloud = new Map<string, Uint8Array<ArrayBuffer>>(), log = 'ZenRead/v1/log/', added: string[] = [];
  for (const entry of readdirSync(APP, { recursive: true, withFileTypes: true })) if (entry.isFile()) { const file = path.join(entry.parentPath, entry.name); cloud.set(path.relative(APP, file), new Uint8Array(readFileSync(file))); }
  const db = await openDatabase('library', { indexedDB: new IDBFactory(), IDBKeyRange });
  let now = 1_764_200_300_000, id = 0;
  const storage = new LibraryStorage(db, { clock: () => now, uuid: () => `00000000-0000-4000-8000-${String(++id).padStart(12, '0')}` });
  const client = new LibraryClient({ storage, locks, clock: () => now, createTransport: () => ({
    async list(at) { const prefix = `${at.join('/')}/`, names = [...cloud.keys()].filter(name => name.startsWith(prefix)).map(name => ({ name: name.slice(prefix.length), directory: false })); return names.length ? names : null; },
    async read(at) { return cloud.get(at.join('/'))?.slice().buffer ?? null; },
    async add(directory, name, bytes) { const at = [...directory, name].join('/'); added.push(at); cloud.set(at, bytes.slice()); },
  }) });
  const connected = await client.connect({ baseURL: 'https://dav.example/', folder: '', username: 'reader', password: 'x' });
  if (!connected.ok) throw new Error(connected.code);
  const ws = connected.value.id, done = async (work: (writer: WriterToken) => Promise<Outcome<unknown>>) => { now += 1000; expect(await client.withWriter(ws, BOOK, work)).toMatchObject({ ok: true }); };
  expect(await client.sync(ws)).toMatchObject({ ok: true });
  expect(await client.readAnnotations(ws)).toMatchObject([{ uuid: NOTE, type: 'highlight', note: 'whale', color: 'F6C945' }]);
  const mark = { cfi: 'epubcfi(/6/4!/4/2,/1:0,/1:4)', text: 'Call', chapter: 'Loomings', color: '62B0F0', position: 0.25 } as const;
  await done(writer => client.changeMark(ws, writer, NOTE, { note: '网页改的 <b>', color: '7CCB8B' }));
  await done(writer => client.submitMark(ws, writer, { ...mark, type: 'underline' }));
  await done(writer => client.submitMark(ws, writer, { ...mark, type: 'bookmark', cfi: 'epubcfi(/6/4!/4,/2,/8)' }));
  await done(writer => client.submitMark(ws, writer, { ...mark, type: 'highlight', cfi: 'epubcfi(/6/4!/4/4,/1:0,/1:2)' }));
  const gone = (await client.readAnnotations(ws)).find(item => item.cfi.includes('/4/4,'))!;
  await done(writer => client.removeMarks(ws, writer, [gone.uuid]));
  expect(await client.sync(ws)).toMatchObject({ ok: true, value: { published: 4 } });
  db.close();
  const segments = added.filter(name => name.startsWith(log));
  expect(segments).toHaveLength(1);
  const name = path.basename(segments[0]!), bytes = Buffer.from(cloud.get(segments[0]!)!);
  expect(name).toBe(`${createHash('sha256').update(bytes).digest('hex')}.json`);
  if (process.env.ZENREAD_UPDATE_FIXTURES) { rmSync(OURS, { recursive: true, force: true }); mkdirSync(OURS, { recursive: true }); writeFileSync(path.join(OURS, name), bytes); return; }
  expect(readdirSync(OURS)).toEqual([name]);
  expect(bytes.equals(readFileSync(path.join(OURS, name)))).toBe(true);
});
