import { test, expect, type APIRequestContext, type Page, type Request } from '@playwright/test';

const fixtureOrigin = 'http://localhost:4175';
const fixtureAuthorization = `Basic ${Buffer.from('m0-fixture:fixture-only-not-a-secret').toString('base64')}`;
const result = (page: Page) => page.locator('#dav-result');
type DavEvidence = { cursor: number; truncated: boolean; entries: Array<{
  seq: number; pathname: string; method: string; status: number; isPreflight: boolean;
  authorization: 'absent' | 'fixture-match' | 'other'; cookiePresent: boolean;
  requestedMethod: string; requestedHeaders: string[];
}> };
async function fixtureEvidence(request: APIRequestContext, after?: number): Promise<DavEvidence> {
  const response = await request.get(`${fixtureOrigin}/__evidence${after === undefined ? '' : `?after=${after}`}`);
  expect(response.ok()).toBe(true);
  return await response.json() as DavEvidence;
}

async function probe(page: Page, scenario: string, explicitWrite = false): Promise<void> {
  await page.locator('#dav-scenario').selectOption(scenario);
  if (explicitWrite) await page.locator('#dav-explicit-write').check();
  await page.locator('#dav-probe').click();
}

async function outcome(page: Page, state: 'complete' | 'blocked', reason: string, pages?: number): Promise<void> {
  await expect(result(page)).toHaveAttribute('data-state', state);
  await expect(result(page)).toHaveAttribute('data-reason', reason);
  if (pages !== undefined) await expect(result(page)).toHaveAttribute('data-pages', String(pages));
  await expect(result(page)).toContainText(reason);
}

function fixtureRequests(page: Page): Request[] {
  const requests: Request[] = [];
  page.on('request', request => { if (request.url().startsWith(`${fixtureOrigin}/`)) requests.push(request); });
  return requests;
}

// All acceptance paths start at the M0 UI. There is no direct-fetch replacement for the probe.
test.describe('M0 4175 受控 DAV probe（只验证 fixture，不声明真实 DAV 兼容）', () => {
  test.beforeEach(async ({ page }) => { await page.goto('/app/m0.html'); });

  test('真实 Basic + OPTIONS/CORS，省略环境 Cookie，虚构凭据不落浏览器存储', async ({ page, context }, testInfo) => {
    await context.addCookies([{ name: 'dav-ambient-cookie', value: 'must-not-send', url: fixtureOrigin }]);
    const requests = fixtureRequests(page);
    const before = await fixtureEvidence(context.request);
    await probe(page, 'basic-auth');
    await outcome(page, 'complete', 'VERIFIED', 1);
    const evidence = await fixtureEvidence(context.request, before.cursor);
    await testInfo.attach('dav-server-evidence', { body: JSON.stringify(evidence, null, 2), contentType: 'application/json' });
    expect(evidence.truncated).toBe(false);
    const entries = evidence.entries.filter(entry => entry.pathname === '/dav/basic-auth');
    const options = entries.find(entry => entry.method === 'OPTIONS' && !entry.isPreflight);
    const servedGet = entries.find(entry => entry.method === 'GET');
    expect(options).toMatchObject({ status: 204, authorization: 'absent', cookiePresent: false });
    expect(servedGet).toMatchObject({ status: 200, authorization: 'fixture-match', cookiePresent: false });
    const preflight = entries.find(entry => entry.isPreflight && entry.requestedMethod === 'GET');
    expect(preflight).toMatchObject({ method: 'OPTIONS', status: 204, authorization: 'absent', cookiePresent: false });
    expect(preflight!.requestedHeaders).toContain('authorization');
    expect(preflight!.seq).toBeLessThan(servedGet!.seq);
    expect(options!.seq).toBeLessThan(servedGet!.seq);
    expect(entries.every(entry => ['GET', 'OPTIONS', 'PROPFIND'].includes(entry.method))).toBe(true);
    expect(evidence.entries.length).toBeLessThanOrEqual(256);
    expect(JSON.stringify(evidence)).not.toContain(fixtureAuthorization);
    expect(JSON.stringify(evidence)).not.toContain('fixture-only-not-a-secret');
    expect(JSON.stringify(evidence)).not.toContain('must-not-send');
    const get = requests.find(request => request.method() === 'GET');
    expect(get).toBeDefined();
    expect(get!.headers().authorization).toBe(fixtureAuthorization);
    expect((await get!.allHeaders()).cookie).toBeUndefined();
    expect(requests.every(request => ['GET', 'OPTIONS', 'PROPFIND'].includes(request.method()))).toBe(true);
    const persisted = await page.evaluate(() => JSON.stringify({ local: { ...localStorage }, session: { ...sessionStorage } }));
    expect(persisted).not.toContain('fixture-only-not-a-secret');
    expect(persisted).not.toContain(fixtureAuthorization);
  });

  test('服务端真正拒绝错误的 Basic，不把发出 Authorization 当作认证成功', async ({ page }) => {
    await page.route(`${fixtureOrigin}/dav/basic-auth`, route => {
      if (route.request().method() !== 'GET') return route.continue();
      return route.continue({ headers: { ...route.request().headers(), authorization: 'Basic aW52YWxpZDppbnZhbGlk' } });
    });
    await probe(page, 'basic-auth');
    await outcome(page, 'blocked', 'UNAUTHORIZED', 0);
  });

  for (const [scenario, reason] of [
    ['401', 'UNAUTHORIZED'], ['403', 'FORBIDDEN'], ['digest-only', 'DIGEST_ONLY_UNSUPPORTED'],
    ['429', 'RETRY_LATER'], ['503', 'RETRY_LATER'], ['partial', 'PARTIAL_NOT_COMPLETE'],
    ['bad-hash', 'DIGEST_MISMATCH'], ['new-version', 'UNSUPPORTED_VERSION'],
  ] as const) {
    test(`${scenario} 响应不可显示成功`, async ({ page }) => {
      await probe(page, scenario);
      await outcome(page, 'blocked', reason, 0);
    });
  }

  test('redirect:error 不跟随重定向，也不把 Basic 转发至目标', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'redirect');
    await outcome(page, 'blocked', 'NETWORK_OR_REDIRECT_ERROR', 0);
    expect(requests.some(request => request.url().endsWith('/dav/m0.epub'))).toBe(false);
  });

  test('完整两页 PROPFIND 后才读取并验证 EPUB；分页不触发写操作', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'paginated');
    await outcome(page, 'complete', 'VERIFIED', 2);
    const listings = requests.filter(request => request.method() === 'PROPFIND');
    expect(listings).toHaveLength(2);
    expect(listings[1].url()).toContain('page=2');
    expect(requests.findIndex(request => request.method() === 'GET')).toBeGreaterThan(requests.indexOf(listings[1]));
    expect(requests.every(request => ['GET', 'OPTIONS', 'PROPFIND'].includes(request.method()))).toBe(true);
  });

  test('未完成分页无 next，不提前下载，也不把已读一页当成功', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'pagination-truncated');
    await outcome(page, 'blocked', 'INCOMPLETE_PAGINATION', 1);
    expect(requests.some(request => request.method() === 'GET')).toBe(false);
  });

  test('循环页游标终止，不无限重试', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'pagination-loop');
    await outcome(page, 'blocked', 'PAGINATION_LOOP', 1);
    expect(requests.filter(request => request.method() === 'PROPFIND')).toHaveLength(1);
  });

  test('结果取决于响应中的 Digest challenge，不取决于场景名', async ({ page }) => {
    await page.route(`${fixtureOrigin}/dav/m0.epub`, route => {
      if (route.request().method() !== 'GET') return route.continue();
      return route.fulfill({ status: 401, headers: {
        'Access-Control-Allow-Origin': 'http://localhost:4173',
        'Access-Control-Expose-Headers': 'WWW-Authenticate',
        'WWW-Authenticate': 'Digest realm="changed-response", nonce="fixture"',
      }, body: 'digest required' });
    });
    await probe(page, 'm0.epub');
    await outcome(page, 'blocked', 'DIGEST_ONLY_UNSUPPORTED', 0);
  });

  for (const [header, value, reason] of [
    ['X-M0-Version', '999', 'UNSUPPORTED_VERSION'],
    ['X-M0-Digest', '0'.repeat(64), 'DIGEST_MISMATCH'],
    ['X-M0-Page', 'partial', 'INCOMPLETE_PAGINATION'],
  ] as const) {
    test(`普通成功场景也真正检查 ${header}`, async ({ page }) => {
      await page.route(`${fixtureOrigin}/dav/m0.epub`, async route => {
        if (route.request().method() !== 'GET') return route.continue();
        const response = await route.fetch();
        await route.fulfill({ response, headers: { ...response.headers(), [header.toLowerCase()]: value } });
      });
      await probe(page, 'm0.epub');
      await outcome(page, 'blocked', reason, 0);
    });
  }

  test('缺少完整性元数据不默认为成功', async ({ page }) => {
    await page.route(`${fixtureOrigin}/dav/m0.epub`, async route => {
      if (route.request().method() !== 'GET') return route.continue();
      const response = await route.fetch();
      const headers = response.headers();
      delete headers['x-m0-digest'];
      await route.fulfill({ response, headers });
    });
    await probe(page, 'm0.epub');
    await outcome(page, 'blocked', 'MISSING_INTEGRITY_METADATA', 0);
  });

  test('CORS不允许A源时阻断，不用no-cors伪成功', async ({ page }) => {
    await page.route(`${fixtureOrigin}/dav/m0.epub`, async route => {
      if (route.request().method() !== 'GET') return route.continue();
      const response = await route.fetch();
      await route.fulfill({ response, headers: { ...response.headers(), 'access-control-allow-origin': 'http://localhost:4174' } });
    });
    await probe(page, 'm0.epub');
    await outcome(page, 'blocked', 'NETWORK_OR_REDIRECT_ERROR', 0);
  });

  for (const [body, reason] of [
    ['<not-xml', 'INVALID_DAV_LISTING'],
    ['<d:multistatus xmlns:d="DAV:"><d:response><d:href>/dav/m0.epub</d:href><d:status>HTTP/1.1 403 Forbidden</d:status></d:response></d:multistatus>', 'DAV_ENTRY_FAILED'],
  ] as const) {
    test(`分页正文检查：${reason}`, async ({ page }) => {
      await page.route(`${fixtureOrigin}/dav/paginated`, async route => {
        if (route.request().method() !== 'PROPFIND') return route.continue();
        const response = await route.fetch();
        await route.fulfill({ response, body });
      });
      await probe(page, 'paginated');
      await outcome(page, 'blocked', reason, 0);
    });
  }

  test('分页下一页越出固定 fixture origin 时在发请求前阻止', async ({ page }) => {
    const escaped: string[] = [];
    await page.route('http://localhost:4176/**', route => { escaped.push(route.request().url()); return route.abort(); });
    await page.route(`${fixtureOrigin}/dav/paginated`, async route => {
      if (route.request().method() !== 'PROPFIND') return route.continue();
      const response = await route.fetch();
      await route.fulfill({ response, headers: { ...response.headers(), 'x-m0-next': 'http://localhost:4176/dav/page' } });
    });
    await probe(page, 'paginated');
    await outcome(page, 'blocked', 'UNSAFE_FIXTURE_URL', 1);
    expect(escaped).toEqual([]);
  });

  test('OPTIONS 无读能力声明时不继续请求正文', async ({ page }) => {
    const requests = fixtureRequests(page);
    await page.route(`${fixtureOrigin}/dav/m0.epub`, async route => {
      if (route.request().method() !== 'OPTIONS') return route.continue();
      await route.fulfill({ status: 204, headers: {
        'Access-Control-Allow-Origin': 'http://localhost:4173',
        'Access-Control-Allow-Methods': 'OPTIONS',
        'Access-Control-Allow-Headers': 'Authorization,Depth,Content-Type,X-M0-Explicit-Write,Destination',
        'Access-Control-Expose-Headers': 'Allow,DAV',
        Allow: 'OPTIONS', DAV: '1',
      } });
    });
    await probe(page, 'm0.epub');
    await outcome(page, 'blocked', 'DAV_CAPABILITY_MISSING', 0);
    expect(requests.some(request => request.method() === 'GET')).toBe(false);
  });

  test('未显式授权 write 时连 fixture MOVE 都不发送', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'write');
    await outcome(page, 'blocked', 'EXPLICIT_FIXTURE_WRITE_REQUIRED', 0);
    expect(requests).toHaveLength(0);
  });

  test('显式授权仅向固定 fixture 发一次 MOVE，不触真实 DAV 或 PUT', async ({ page }) => {
    const requests = fixtureRequests(page);
    await probe(page, 'write', true);
    await outcome(page, 'complete', 'FIXTURE_MOVE_VERIFIED', 0);
    const moves = requests.filter(request => request.method() === 'MOVE');
    expect(moves).toHaveLength(1);
    expect(moves[0].url()).toBe(`${fixtureOrigin}/dav/write`);
    expect(moves[0].headers()['x-m0-explicit-write']).toBe('fixture-only');
    expect(moves[0].headers().destination).toBe(`${fixtureOrigin}/dav/write-target`);
    expect(requests.some(request => request.method() === 'PUT')).toBe(false);
  });
  test('MOVE能力响应尚未返回时关闭并转移原writer租约，放行OPTIONS也不发送MOVE', async ({ page, context }) => {
    await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
    const requests = fixtureRequests(page);
    let releaseOptions: () => void = () => {};
    const gate = new Promise<void>(resolve => { releaseOptions = resolve; });
    let held = false;
    await page.route(`${fixtureOrigin}/dav/write`, async route => {
      if (route.request().method() === 'OPTIONS') { held = true; await gate; }
      await route.continue();
    });
    const successor = await context.newPage(); await successor.goto('/app/m0.html');
    await expect(successor.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'read-only');
    const acquired = successor.evaluate(() => new Promise<boolean>(resolve => {
      void navigator.locks.request('zen-read-m0-writer', { mode: 'exclusive' }, async () => {
        resolve(true);
        await new Promise<void>(release => { Reflect.set(window, '__releaseFixtureWriter', release); });
      });
    }));
    try {
      await probe(page, 'write', true);
      await expect.poll(() => held).toBe(true);
      await page.locator('#close-book').click();
      await expect(page.locator('#reader-state')).toContainText('已关闭');
      expect(await acquired).toBe(true);
      await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'read-only');
      releaseOptions();
      await outcome(page, 'blocked', 'ABORTED', 0);
      expect(requests.filter(request => request.method() === 'MOVE')).toHaveLength(0);
    } finally {
      releaseOptions();
      await successor.evaluate(() => { const release = Reflect.get(window, '__releaseFixtureWriter'); if (typeof release === 'function') release(); });
      await successor.close();
    }
  });
});
