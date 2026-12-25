import { describe, expect, it, vi } from 'vitest';
import { cacheName, isPrecacheRequest, installPrecache, preparationMessage, verifyPrecache, type PrecacheManifest } from '../../src/offline/lifecycle';
import { parseWorkerStatus, registerOffline } from '../../src/offline/register';

describe('双源离线生命周期合同', () => {
  const origin = 'https://app.example';
  const manifest: PrecacheManifest = {
    protocol: 1,
    buildId: '0123456789abcdef',
    resources: [{ path: '/index.html', sha256: 'a'.repeat(64) }],
  };

  it('缓存名包含源与build，不共享A/R缓存', () => {
    expect(cacheName('app', manifest.buildId)).not.toBe(cacheName('reader', manifest.buildId));
    expect(cacheName('app', manifest.buildId)).toContain(manifest.buildId);
  });

  it('只承认同源、GET、精确预缓存路径', () => {
    expect(isPrecacheRequest(new Request(`${origin}/`), manifest, origin)).toBe(true);
    expect(isPrecacheRequest(new Request(`${origin}/index.html`, { method: 'POST' }), manifest, origin)).toBe(false);
    expect(isPrecacheRequest(new Request('https://reader.example/index.html'), manifest, origin)).toBe(false);
    expect(isPrecacheRequest(new Request(`${origin}/book.epub`), manifest, origin)).toBe(false);
  });

  it('子路径下只有自己的目录算入口，落地页的根路径不归它管', () => {
    const nested: PrecacheManifest = { ...manifest, resources: [{ path: '/app/index.html', sha256: 'a'.repeat(64) }] };
    expect(isPrecacheRequest(new Request(`${origin}/app/`), nested, origin, '/app/')).toBe(true);
    expect(isPrecacheRequest(new Request(`${origin}/app/#/read/local/abc`), nested, origin, '/app/')).toBe(true);
    expect(isPrecacheRequest(new Request(`${origin}/`), nested, origin, '/app/')).toBe(false);
    expect(isPrecacheRequest(new Request(`${origin}/index.html`), nested, origin, '/app/')).toBe(false);
  });

  it('跨源同路径不能命中预缓存', () => {
    expect(isPrecacheRequest(new Request('https://reader.example/index.html'), manifest, origin)).toBe(false);
  });

  it('拒绝重定向、opaque和摘要不匹配，不宣布完成', async () => {
    const cache = { put: vi.fn(), match: vi.fn() };
    const fetcher = vi.fn(async () => new Response('wrong', { status: 200 }));
    await expect(installPrecache(manifest, cache, fetcher)).rejects.toThrow('PRECACHE_DIGEST_MISMATCH');
    expect(cache.put).not.toHaveBeenCalled();
  });

  it('预缓存并行下载但数量有限，全部校验通过后才写入', async () => {
    const digest = 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855';
    const many: PrecacheManifest = { ...manifest, resources: Array.from({ length: 30 }, (_, i) => ({ path: `/f${i}.js`, sha256: digest })) };
    let running = 0, most = 0;
    const slow = (failAt?: string) => vi.fn(async (input: RequestInfo | URL) => {
      most = Math.max(most, ++running);
      await new Promise(resolve => setTimeout(resolve, 1));
      running--;
      return new Response(new URL((input as Request).url).pathname === failAt ? 'wrong' : '', { status: 200 });
    });
    const put = vi.fn(async (_request: RequestInfo | URL, _response: Response) => {});
    await installPrecache(many, { put, match: vi.fn() }, slow());
    expect(new Set(put.mock.calls.map(([request]) => new URL((request as Request).url).pathname)).size).toBe(30);
    expect(most).toBeGreaterThan(1);
    expect(most).toBeLessThanOrEqual(6);

    put.mockClear();
    const failing = slow('/f5.js');
    await expect(installPrecache(many, { put, match: vi.fn() }, failing)).rejects.toThrow('PRECACHE_DIGEST_MISMATCH');
    expect(put).not.toHaveBeenCalled();
    expect(failing.mock.calls.length).toBeLessThan(15);
  });

  it('准备消息是窄协议且保留build握手', () => {
    expect(preparationMessage('reader', manifest.buildId, 'ready')).toEqual({
      protocol: 1, type: 'offline-preparation', side: 'reader', buildId: manifest.buildId, state: 'ready',
    });
  });
  it('worker状态必须nonce精确匹配且拒绝额外字段及非boolean完成位', () => {
    const nonce = '123e4567-e89b-42d3-a456-426614174000';
    const status = { protocol: 1, type: 'offline-status', nonce, side: 'reader', buildId: manifest.buildId, complete: true };
    expect(parseWorkerStatus(status, nonce)?.buildId).toBe(manifest.buildId);
    expect(parseWorkerStatus({ ...status, complete: 'true' }, nonce)).toBeUndefined();
    expect(parseWorkerStatus({ ...status, extra: 1 }, nonce)).toBeUndefined();
    expect(parseWorkerStatus(status, 'wrong')).toBeUndefined();
  });
  it('缓存完整性重新摘要校验，缺失或字节损坏返回false且不删除缓存', async () => {
    const resources: PrecacheManifest = { protocol: 1, buildId: manifest.buildId, resources: [{ path: '/index.html', sha256: 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855' }] };
    const match = vi.fn(async () => new Response(''));
    const cache = { match, put: vi.fn() };
    await expect(verifyPrecache(resources, cache)).resolves.toBe(true);
    match.mockImplementation(async () => new Response('tampered'));
    await expect(verifyPrecache(resources, cache)).resolves.toBe(false);
    expect(cache.put).not.toHaveBeenCalled();
  });
  it('SW容器缺失或register被策略拒绝时返回明确支持状态', async () => {
    const host = { isSecureContext: true, dispatchEvent: vi.fn(), location: { origin }, parent: undefined };
    host.parent = host as never;
    vi.stubGlobal('window', host);
    vi.stubGlobal('CustomEvent', class { constructor(readonly type: string, readonly options: unknown) {} });
    const build = { protocol: 1 as const, buildId: manifest.buildId, appOrigin: origin, readerOrigin: 'https://reader.example' };
    try {
      await expect(registerOffline('app', build, {} as Navigator)).resolves.toMatchObject({ state: 'unsupported' });
      const blocked = { serviceWorker: { addEventListener: vi.fn(), register: vi.fn(async () => { throw new Error('POLICY_DENIED'); }) } };
      await expect(registerOffline('app', build, blocked as unknown as Navigator)).resolves.toMatchObject({ state: 'blocked', reason: 'SERVICE_WORKER_REGISTRATION_REJECTED' });
      const uncontrolled = (registration: object) => ({ serviceWorker: { addEventListener: vi.fn(), register: vi.fn(async () => ({ addEventListener: vi.fn(), ...registration })) } }) as unknown as Navigator;
      await expect(registerOffline('app', build, uncontrolled({ active: {} }))).resolves.toMatchObject({ state: 'blocked', reason: 'NOT_CONTROLLED_REOPEN_REQUIRED' });
      // A first install that failed leaves nothing active, so it must not read as "cached".
      await expect(registerOffline('app', build, uncontrolled({}))).resolves.toMatchObject({ state: 'error', reason: 'PRECACHE_INSTALL_FAILED' });
    } finally { vi.unstubAllGlobals(); }
  });
});
