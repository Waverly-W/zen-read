import { createHash } from 'node:crypto';
import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AccountInput } from '../../src/domain/contracts';
import type { SyncRecord } from '../../src/domain/projection';
import { normalizeAccountInput, resolveDavPath } from '../../src/security/url';
import type { LockManagerLike } from '../../src/storage/locks';
import { openDatabase, type PolicyRow, type ZenDatabase } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';
import { AutoSync } from '../../src/sync/auto';
import { LibraryClient } from '../../src/sync/client';
import { createDavTransport, type Transport } from '../../src/sync/dav';
import { SyncFailure } from '../../src/sync/failure';
import { RequestPolicy } from '../../src/sync/policy';

const sha = (bytes: string | Uint8Array): string => createHash('sha256').update(bytes).digest('hex');
const BOOK = new TextEncoder().encode('book file'), HASH = sha(BOOK), OTHER = 'b'.repeat(64);
const rec = (kind: string, id: string, updatedAt: number, data?: Record<string, unknown>, deleted = false): SyncRecord => ({ kind, id, updatedAt, device: 'phone', deleted, ...(data ? { data } : {}) });
const book = (id = HASH, at = 1): SyncRecord => rec('book', id, at, { title: '书', author: '', format: 'EPUB', createdAt: at });
const progress = (value: number, at: number, id = HASH): SyncRecord => rec('progress', id, at, { location: `epubcfi(/6/${at}!/4)`, progress: value });

/** The cloud folder, with switches for what goes wrong. */
class Cloud implements Transport {
  files = new Map<string, Uint8Array<ArrayBuffer>>(); log: string[] = []; before: (operation: string, name: string) => void | Promise<void> = () => {}; after: (operation: string, name: string) => void | Promise<void> = () => {};
  constructor() { this.put('ZenRead/v1/manifest.json', JSON.stringify({ format: 'zenread-sync', version: 1 })); }
  put(name: string, content: string | Uint8Array): void { this.files.set(name, new Uint8Array(typeof content === 'string' ? new TextEncoder().encode(content) : content)); }
  segment(records: unknown[], extra: Record<string, unknown> = {}): string {
    const text = JSON.stringify({ format: 'zenread-sync-segment', version: 1, device: 'phone', createdAt: 1, records, ...extra }), digest = sha(text);
    this.put(`ZenRead/v1/log/${digest}.json`, text); return digest;
  }
  segments(): Array<{ records: SyncRecord[] }> { return [...this.files].filter(([name]) => name.startsWith('ZenRead/v1/log/')).map(([, bytes]) => JSON.parse(new TextDecoder().decode(bytes))); }
  async list(path: string[]) {
    const prefix = `${path.join('/')}/`; this.log.push(`LIST ${path.at(-1)}`); await this.before('LIST', prefix);
    const names = [...this.files.keys()].filter(name => name.startsWith(prefix)).map(name => ({ name: name.slice(prefix.length), directory: false }));
    return names.length ? names : null;
  }
  async read(path: string[]) {
    const name = path.join('/'); this.log.push(`GET ${path.at(-1)}`); await this.before('GET', name);
    const bytes = this.files.get(name); return bytes ? bytes.slice().buffer : null;
  }
  async add(directory: string[], name: string, bytes: Uint8Array<ArrayBuffer>) {
    this.log.push(`ADD ${name}`); await this.before('ADD', name);
    this.files.set([...directory, name].join('/'), bytes.slice()); await this.after('ADD', name);
  }
}
const locks = (): LockManagerLike => {
  const held = new Set<string>();
  return { async request(name, _options, callback) { if (held.has(name)) return callback(null); held.add(name); try { return await callback({}); } finally { held.delete(name); } } };
};
const input: AccountInput = { baseURL: 'https://dav.example/', folder: '', username: 'reader', password: 'secret' };
const opened: ZenDatabase[] = [];
async function setup(cloud = new Cloud()) {
  const db = await openDatabase('library', { indexedDB: new IDBFactory(), IDBKeyRange }); opened.push(db);
  let now = 10_000;
  const storage = new LibraryStorage(db, { clock: () => ++now });
  const clouds: Record<string, Transport> = { reader: cloud };
  const client = new LibraryClient({ storage, locks: locks(), clock: () => now, createTransport: ({ account, signal }) => {
    const target = clouds[account.username]!;
    const alive = async <T>(work: () => Promise<T>): Promise<T> => { signal.throwIfAborted(); const value = await work(); signal.throwIfAborted(); return value; };
    return { list: path => alive(() => target.list(path)), read: (path, max) => alive(() => target.read(path, max)), add: (dir, name, bytes) => alive(() => target.add(dir, name, bytes)) };
  } });
  const connect = async (username = 'reader') => { const result = await client.connect({ ...input, username }); if (!result.ok) throw new Error(result.code); return result.value.id; };
  const shown = async (ws: string) => { const result = await client.readSnapshot(ws); if (!result.ok) throw new Error(result.code); return result.value; };
  const read = async (ws: string, fraction: number, id = HASH) => { const writer = (await client.acquireWriter(ws, id))!; const result = await client.submitProgress(ws, writer, { cfi: `epubcfi(/6/2!/4/${Math.round(fraction * 1000) * 2})`, fraction }); await writer.release(); return result; };
  return { db, storage, client, cloud, clouds, connect, shown, read };
}
afterEach(() => { for (const db of opened.splice(0)) db.close(); });

describe('同步引擎', () => {
  it('没有数据的文件夹只提示，不建目录；连接时不写任何东西', async () => {
    const cloud = new Cloud(); cloud.files.clear();
    const { client, storage } = await setup(cloud);
    expect(await client.connect(input)).toEqual({ ok: false, code: 'NO_DATA' });
    expect(cloud.log).toEqual(['GET manifest.json']);
    expect(await storage.workspaces()).toEqual([]);
  });
  it('只发布自己写的进度，不重发手机的记录和未知类型，之后手机能读到', async () => {
    const { client, cloud, connect, shown, read } = await setup();
    const future = rec('futurekind', 'x', 3, { anything: [1] });
    cloud.segment([book(), progress(0.5, 5000), future]);
    const ws = await connect();
    expect(await client.sync(ws)).toEqual({ ok: true, value: { cloudEmpty: false, published: 0, books: 1 } });
    await read(ws, 0.2);
    expect((await shown(ws)).pending).toBe(1);
    expect(await client.sync(ws)).toMatchObject({ ok: true, value: { published: 1 } });
    const mine = cloud.segments().at(-1)!.records;
    expect(mine).toHaveLength(1);
    expect(mine[0]).toMatchObject({ kind: 'progress', id: HASH, data: { progress: 0.2 }, deleted: false });
    expect(mine[0]!.updatedAt).toBeGreaterThan(5000);
    expect(await shown(ws)).toMatchObject({ pending: 0, sync: { phase: 'idle', error: null } });
    expect((await shown(ws)).cloudConfirmedAt).not.toBeNull();
    expect(cloud.segments()).toHaveLength(2);
    // Nothing new: only the manifest and the listing are read again.
    cloud.log = [];
    await client.sync(ws);
    expect(cloud.log.filter(line => !line.includes('covers'))).toEqual(['GET manifest.json', 'LIST log']);
  });
  it('多次翻页只发最后的位置，发布期间的新编辑留到下一次', async () => {
    const { client, cloud, connect, shown, read } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws);
    await read(ws, 0.1); await read(ws, 0.2);
    let once = true;
    cloud.before = async operation => { if (operation === 'ADD' && once) { once = false; await read(ws, 0.3); } };
    expect(await client.sync(ws)).toMatchObject({ ok: true, value: { published: 1 } });
    expect(cloud.segments().at(-1)!.records[0]!.data!.progress).toBe(0.2);
    expect(await shown(ws)).toMatchObject({ pending: 1, books: [{ progress: 0.3 }] });
    await client.sync(ws);
    expect(cloud.segments().at(-1)!.records[0]!.data!.progress).toBe(0.3);
    expect((await shown(ws)).pending).toBe(0);
  });
  it('上传成功但确认前断线：保留待同步，下次从云端认出，不重复发布', async () => {
    const { client, cloud, connect, shown, read } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws); await read(ws, 0.4);
    cloud.after = () => { throw new SyncFailure('UNREACHABLE', 'MOVE'); };
    expect(await client.sync(ws)).toMatchObject({ ok: false, code: 'UNREACHABLE' });
    expect(await shown(ws)).toMatchObject({ pending: 1, sync: { phase: 'failed', error: 'UNREACHABLE' } });
    cloud.after = () => {};
    expect(await client.sync(ws)).toMatchObject({ ok: true, value: { published: 0 } });
    expect(await shown(ws)).toMatchObject({ pending: 0, books: [{ progress: 0.4 }] });
    expect(cloud.segments()).toHaveLength(2);
  });
  it('写进去的内容读回来不一样就不算同步', async () => {
    const { client, cloud, connect, shown, read } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws); await read(ws, 0.4);
    cloud.after = (_operation, name) => cloud.put(`ZenRead/v1/log/${name}`, 'cut off');
    expect(await client.sync(ws)).toMatchObject({ ok: false, code: 'PUBLISH_UNCONFIRMED' });
    expect((await shown(ws)).pending).toBe(1);
  });
  it.each([
    ['坏分段', (cloud: Cloud) => { cloud.put(`ZenRead/v1/log/${'0'.repeat(64)}.json`, 'broken'); }, 'SEGMENT_CORRUPT'],
    ['较新分段', (cloud: Cloud) => { cloud.segment([], { version: 2 }); }, 'NEWER_VERSION'],
    ['较新 manifest', (cloud: Cloud) => { cloud.put('ZenRead/v1/manifest.json', JSON.stringify({ format: 'zenread-sync', version: 2 })); }, 'NEWER_VERSION'],
    ['无效记录', (cloud: Cloud) => { cloud.segment([{ kind: 'book', id: '../x', updatedAt: 1, data: {} }]); }, 'UNREADABLE'],
    ['列表不完整', (cloud: Cloud) => { cloud.before = (operation, name) => { if (operation === 'LIST' && name.endsWith('log/')) throw new SyncFailure('LISTING_INCOMPLETE'); }; }, 'LISTING_INCOMPLETE'],
    ['日志消失', (cloud: Cloud) => { for (const name of [...cloud.files.keys()]) if (name.includes('/log/')) cloud.files.delete(name); }, 'LOG_MISSING'],
  ])('%s：不发布、不动旧快照、待同步保留', async (_label, damage, code) => {
    const { client, cloud, connect, shown, read } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws); await read(ws, 0.4);
    const before = await shown(ws);
    damage(cloud); cloud.log = [];
    expect(await client.sync(ws)).toMatchObject({ ok: false, code });
    const after = await shown(ws);
    expect(cloud.log.some(line => line.startsWith('ADD'))).toBe(false);
    expect(after).toMatchObject({ books: before.books, pending: 1, snapshotAt: before.snapshotAt, sync: { phase: 'failed', error: code } });
  });
  it('分段在读取时被手机压缩掉：重新列一次目录后继续', async () => {
    const { client, cloud, connect, shown } = await setup();
    const old = cloud.segment([book()]);
    let once = true;
    cloud.before = (operation, name) => { if (once && operation === 'GET' && name.includes(old)) { once = false; cloud.files.delete(name); cloud.segment([book(), progress(0.7, 9)]); } };
    const ws = await connect();
    expect(await client.sync(ws)).toMatchObject({ ok: true });
    expect((await shown(ws)).books[0]!.progress).toBe(0.7);
  });
  it('待同步的书后来被设为私密，进度不再发布', async () => {
    const { client, cloud, connect, read, shown, storage } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws); await read(ws, 0.4);
    cloud.segment([rec('bookhidden', HASH, 50, { hidden: true })]);
    expect(await client.sync(ws)).toMatchObject({ ok: true, value: { published: 0, books: 0 } });
    expect(await shown(ws)).toMatchObject({ books: [], pending: 0 });
    expect(await storage.capturePending(ws)).toHaveLength(1);
  });
  it('没有 Web Locks 时不同步', async () => {
    const { storage, cloud } = await setup();
    cloud.segment([book()]);
    const client = new LibraryClient({ storage, createTransport: () => cloud });
    const result = await client.connect(input); if (!result.ok) throw new Error(result.code);
    expect(await client.sync(result.value.id)).toEqual({ ok: false, code: 'NO_LOCKS' });
  });
});

describe('账号与下载', () => {
  it('连上以后，发起连接的页面关掉不影响这个连接', async () => {
    const { client, cloud } = await setup();
    cloud.segment([book()]);
    const caller = new AbortController(), result = await client.connect(input, caller.signal);
    caller.abort();
    expect(result.ok && await client.sync(result.value.id)).toMatchObject({ ok: true });
  });
  it('断开账号后，迟到的响应不写入；重新连接能继续', async () => {
    const { client, cloud, connect, shown } = await setup();
    cloud.segment([book()]);
    const ws = await connect();
    let release = (): void => {};
    const held = new Promise<void>(resolve => { release = resolve; });
    cloud.before = async operation => { if (operation === 'LIST') await held; };
    const running = client.sync(ws);
    client.disconnect(ws); release();
    expect(await running).toMatchObject({ ok: false, code: 'CANCELLED' });
    expect(await shown(ws)).toMatchObject({ books: [], policyReady: false, sync: { phase: 'disconnected' } });
    cloud.before = () => {};
    expect(await connect()).toBe(ws);
    expect(await client.sync(ws)).toMatchObject({ ok: true });
  });
  it('两个账号的书、文件和待同步互不串', async () => {
    const { client, cloud, clouds, connect, shown, read, storage } = await setup();
    const second = new Cloud(); clouds.other = second;
    cloud.segment([book()]); cloud.put(`ZenRead/v1/books/${HASH}.epub`, BOOK); second.segment([book()]);
    const one = await connect(), two = await connect('other');
    await client.sync(one); await client.sync(two);
    expect((await client.download(one, HASH)).ok).toBe(true);
    await read(one, 0.6);
    expect((await shown(two)).books[0]).toMatchObject({ availability: 'remote', progress: 0 });
    expect(await storage.blob(two, HASH, 'book')).toBeNull();
    await client.sync(two);
    expect(second.segments()).toHaveLength(1);
  });
  it('文件还没传上来、内容不对、断线都不算下载成功，也不会删掉书', async () => {
    const { client, cloud, connect, shown, storage } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws);
    const name = `ZenRead/v1/books/${HASH}.epub`;
    expect(await client.download(ws, HASH)).toMatchObject({ ok: false, code: 'NOT_UPLOADED' });
    expect((await shown(ws)).books[0]).toMatchObject({ availability: 'missing' });
    cloud.put(name, 'wrong');
    expect(await client.download(ws, HASH)).toMatchObject({ ok: false, code: 'BOOK_CORRUPT' });
    expect((await shown(ws)).books[0]).toMatchObject({ availability: 'failed', downloadError: 'BOOK_CORRUPT' });
    expect(await storage.blob(ws, HASH, 'book')).toBeNull();
    cloud.put(name, BOOK);
    const [first, same] = await Promise.all([client.download(ws, HASH), client.download(ws, HASH)]);
    expect(first).toBe(same);
    expect((await shown(ws)).books[0]).toMatchObject({ availability: 'ready', downloadError: null });
    client.disconnect(ws);
    expect((await client.download(ws, HASH)).ok).toBe(true);
  });
  it('没有写入锁或锁已释放，进度写不进去', async () => {
    const { client, cloud, connect } = await setup();
    cloud.segment([book(), book(OTHER)]);
    const ws = await connect(); await client.sync(ws);
    const writer = (await client.acquireWriter(ws, HASH))!;
    expect(await client.acquireWriter(ws, HASH)).toBeNull();
    await writer.release();
    expect(await client.submitProgress(ws, writer, { cfi: 'epubcfi(/6/2)', fraction: 0.1 })).toEqual({ ok: false, code: 'READ_ONLY' });
  });
  it('连上以后云端数据整个不见了：不说已同步，书架保留', async () => {
    const { client, cloud, connect, shown } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws);
    cloud.files.clear();
    await client.sync(ws);
    expect(await shown(ws)).toMatchObject({ books: [{ hash: HASH }], sync: { phase: 'failed', error: 'NO_DATA' } });
  });
  it('密码错误会断开，不反复重试', async () => {
    const { client, cloud, connect, shown } = await setup();
    cloud.segment([book()]);
    const ws = await connect(); await client.sync(ws);
    cloud.before = () => { throw new SyncFailure('UNAUTHORIZED'); };
    expect(await client.sync(ws)).toMatchObject({ ok: false, code: 'UNAUTHORIZED' });
    expect(client.isConnected(ws)).toBe(false);
    expect(await shown(ws)).toMatchObject({ books: [{ hash: HASH }], sync: { phase: 'disconnected', error: 'UNAUTHORIZED' } });
    expect(await client.sync(ws)).toEqual({ ok: false, code: 'NOT_CONNECTED' });
  });
});

describe('WebDAV 传输', () => {
  const account = (() => { const value = normalizeAccountInput({ baseURL: 'https://dav.example/root', folder: '我的 书', username: '读者' }); if (!value.ok) throw new Error(); return value.value; })();
  const state = (): PolicyRow => ({ ws: 'w', blockedUntil: 0, lastBusy: 0, failures: 0, moveSupported: null });
  type Call = { url: string; init: RequestInit };
  function transport(answer: (call: Call) => Response | Promise<Response>, policyState = state(), clock = () => 1000) {
    const calls: Call[] = [], saved: PolicyRow[] = [];
    const policy = new RequestPolicy(policyState, 'dav.example', async next => { saved.push({ ...next }); }, clock, () => 0);
    const dav = createDavTransport({ account, password: '密码', policy, signal: new AbortController().signal, fetch: (async (url: string, init: RequestInit) => { calls.push({ url, init }); return answer({ url, init }); }) as typeof fetch });
    return { dav, calls, saved, policyState };
  }
  it('只向设定的根发送凭据，不带 Cookie、不跟随跳转；中文账号按 UTF-8 编码', async () => {
    const { dav, calls } = transport(() => new Response('x'));
    await dav.read(['ZenRead', 'v1', 'manifest.json'], 10);
    expect(calls[0]!.url).toBe('https://dav.example/root/%E6%88%91%E7%9A%84%20%E4%B9%A6/ZenRead/v1/manifest.json');
    expect(calls[0]!.init).toMatchObject({ credentials: 'omit', redirect: 'error', cache: 'no-store', referrerPolicy: 'no-referrer' });
    expect((calls[0]!.init.headers as Record<string, string>).Authorization).toBe(`Basic ${Buffer.from('读者:密码').toString('base64')}`);
    await expect(dav.read(['..', 'x'], 10)).rejects.toMatchObject({ code: 'UNSAFE_PATH' });
    expect(calls).toHaveLength(1);
  });
  it('先传临时名再改名；只有明确不支持 MOVE 才直接写，并记住', async () => {
    const first = transport(({ init }) => new Response(null, { status: init.method === 'MOVE' ? 201 : 201 }));
    await first.dav.add(['log'], 'a.json', new Uint8Array([1]));
    expect(first.calls.map(call => call.init.method)).toEqual(['PUT', 'MOVE']);
    expect(first.calls[0]!.url).toMatch(/\/log\/\.zenread-[0-9a-f-]{36}\.part$/);
    expect((first.calls[1]!.init.headers as Record<string, string>).Destination).toMatch(/\/log\/a\.json$/);
    const second = transport(({ init }) => new Response(null, { status: init.method === 'MOVE' ? 405 : 201 }));
    await second.dav.add(['log'], 'a.json', new Uint8Array([1])); await second.dav.add(['log'], 'b.json', new Uint8Array([1]));
    expect(second.calls.map(call => call.init.method)).toEqual(['PUT', 'MOVE', 'PUT', 'PUT']);
    expect(second.saved.at(-1)!.moveSupported).toBe(false);
    for (const answer of [() => new Response(null, { status: 502 }), () => { throw new TypeError('Failed to fetch'); }]) {
      const third = transport(call => call.init.method === 'MOVE' ? answer() : new Response(null, { status: 201 }));
      await expect(third.dav.add(['log'], 'a.json', new Uint8Array([1]))).rejects.toBeInstanceOf(SyncFailure);
      expect(third.calls.map(call => call.init.method)).toEqual(['PUT', 'MOVE']);
    }
  });
  it('浏览器重发 MOVE 得到 404 时，由读回核对来判断是否成功', async () => {
    const { dav, calls, saved } = transport(({ init }) => new Response(null, { status: init.method === 'MOVE' ? 404 : 201 }));
    await dav.add(['log'], 'a.json', new Uint8Array([1]));
    expect(calls.map(call => call.init.method)).toEqual(['PUT', 'MOVE']);
    expect(saved).toEqual([]);
  });
  it('429/503 后停发请求，刷新页面也不解除', async () => {
    let now = 1000;
    const { dav, calls, saved, policyState } = transport(() => new Response(null, { status: 503, headers: { 'Retry-After': '120' } }), state(), () => now);
    await expect(dav.read(['a'], 10)).rejects.toMatchObject({ code: 'RATE_LIMITED', detail: '121000' });
    await expect(dav.read(['a'], 10)).rejects.toMatchObject({ code: 'RATE_LIMITED' });
    expect(calls).toHaveLength(1);
    const reloaded = transport(() => new Response('ok'), saved.at(-1)!, () => now);
    await expect(reloaded.dav.read(['a'], 10)).rejects.toMatchObject({ code: 'RATE_LIMITED' });
    now = 121_001;
    await expect(reloaded.dav.read(['a'], 10)).resolves.toBeInstanceOf(ArrayBuffer);
    expect(policyState.failures).toBe(1);
  });
  it('区分认证失败、仅支持 Digest、无权限、超大内容和连不上', async () => {
    const code = (response: () => Response) => transport(response).dav.read(['a'], 4).catch((error: SyncFailure) => error.code);
    expect(await code(() => new Response(null, { status: 401 }))).toBe('UNAUTHORIZED');
    expect(await code(() => new Response(null, { status: 401, headers: { 'WWW-Authenticate': 'Digest realm="x"' } }))).toBe('DIGEST_ONLY');
    expect(await code(() => new Response(null, { status: 403 }))).toBe('FORBIDDEN');
    expect(await code(() => new Response('too long'))).toBe('TOO_LARGE');
    expect(await code(() => { throw new TypeError('Failed to fetch'); })).toBe('UNREACHABLE');
    expect(await transport(() => new Response(null, { status: 404 })).dav.read(['a'], 4)).toBeNull();
  });
  it('明文 HTTP 只在开发构建里允许访问本机测试服务', () => {
    const make = (baseURL: string, loopback?: boolean) => normalizeAccountInput({ baseURL, folder: '', username: 'u' }, { loopback });
    expect(make('http://localhost:4175/dav/').ok).toBe(false);
    expect(make('http://192.168.1.2:5005/', true).ok).toBe(false);
    expect(make('http://localhost.evil.example:80/', true).ok).toBe(false);
    const local = make('http://localhost:4175/dav/', true);
    expect(local.ok && resolveDavPath(local.value, ['a'])).toEqual({ ok: true, value: 'http://localhost:4175/dav/a' });
  });
});

describe('AutoSync', () => {
  const setup = (results: { ok: boolean }[]) => {
    vi.stubGlobal('document', new EventTarget()); vi.stubGlobal('window', Object.assign(new EventTarget(), { setTimeout }));
    let running: Promise<{ ok: boolean }> | undefined, runs = 0;
    const finish: (() => void)[] = [];
    const client = {
      isConnected: () => true, isSyncing: () => running !== undefined,
      sync: () => running ??= new Promise<{ ok: boolean }>(resolve => { const result = results[runs++]!; finish.push(() => { running = undefined; resolve(result); }); }),
    };
    return { auto: new AutoSync(client as unknown as LibraryClient), runs: () => runs, finish: async () => { finish.shift()!(); await new Promise(resolve => setTimeout(resolve)); } };
  };
  afterEach(() => { vi.unstubAllGlobals(); });
  it('同步进行中又有新进度：结束后只补一次', async () => {
    const { auto, runs, finish } = setup([{ ok: true }, { ok: true }, { ok: true }]);
    auto.now('a'); auto.now('a'); auto.now('a');
    expect(runs()).toBe(1);
    await finish(); expect(runs()).toBe(2);
    await finish(); expect(runs()).toBe(2);
  });
  it('这一次失败了就不接着重试', async () => {
    const { auto, runs, finish } = setup([{ ok: false }]);
    auto.now('a'); auto.now('a');
    await finish(); expect(runs()).toBe(1);
  });
});
