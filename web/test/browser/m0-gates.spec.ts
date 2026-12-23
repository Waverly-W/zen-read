import { test, expect, type BrowserContext, type Frame, type Page, type Response } from '@playwright/test';
import path from 'node:path';

const appOrigin = 'http://localhost:4173';
const readerOrigin = 'http://localhost:4174';
const thirdOrigin = 'http://localhost:4176';
const oldBuild = '0000000000000000';
const fixture = path.join(process.cwd(), 'test/fixtures/epub/m0.epub');
type Delivery = { origin: string; readerSource: boolean; type: string; buildId: string; state?: string; reason?: string };
type SessionSnapshot = { text: string; phase: string | null; offline: string };

async function readerFrame(page: Page): Promise<Frame> {
  const element = await page.locator('#reader-frame').elementHandle();
  const frame = await element?.contentFrame();
  if (!frame) throw new Error('REAL_READER_FRAME_MISSING');
  return frame;
}

async function chapterText(page: Page): Promise<string> {
  return (await Promise.all(page.frames().filter(frame => frame.url().startsWith('blob:'))
    .map(frame => frame.locator('body').innerText()))).join('\n');
}

async function openDemo(page: Page): Promise<void> {
  await page.goto(`${appOrigin}/app/`);
  await expect(page.locator('#open-book')).toBeEnabled();
  await page.locator('#book-file').setInputFiles(fixture);
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready', { timeout: 30_000 });
  await expect.poll(() => chapterText(page)).toContain('风从东边来');
}

async function buildId(page: Page): Promise<string> {
  const value = await page.locator('#build-status div').filter({ has: page.locator('dt', { hasText: /^buildId$/ }) }).locator('dd').evaluate(node => node.textContent ?? '');
  expect(value).toMatch(/^[0-9a-f]{16}$/);
  expect(value).not.toBe(oldBuild);
  return value;
}

async function readerOffline(page: Page): Promise<string> {
  const value = await page.locator('#build-status div').filter({ has: page.locator('dt', { hasText: /^offline supported$/ }) }).locator('dd').evaluate(node => node.textContent ?? '');
  return value.split('/')[1]!;
}

// Passive window-event evidence: no synthetic MessageEvent, no replacement listener,
// no controller/engine test API. Browser-owned source/origin are recorded at delivery.
async function observeMessages(context: BrowserContext): Promise<void> {
  await context.addInitScript(({ appOrigin }) => {
    if (location.origin !== appOrigin || parent !== window) return;
    const deliveries: Delivery[] = [];
    Reflect.set(window, '__t05Deliveries', deliveries);
    window.addEventListener('message', event => {
      const data = event.data;
      if (!data || !['reader-ready', 'offline-preparation'].includes(data.type)) return;
      const frame = document.querySelector<HTMLIFrameElement>('#reader-frame');
      deliveries.push({ origin: event.origin, readerSource: event.source === frame?.contentWindow,
        type: data.type, buildId: data.buildId, state: data.state, reason: data.reason });
    });
  }, { appOrigin });
}

async function deliveries(page: Page): Promise<Delivery[]> {
  return page.evaluate(() => Reflect.get(window, '__t05Deliveries') as Delivery[]);
}

// Capability failure injection is restricted to R inside the real cross-origin iframe.
// A's service worker and top-level R are left alone; no successful state is injected.
async function rejectReaderRegistration(context: BrowserContext): Promise<void> {
  await context.addInitScript(({ readerOrigin }) => {
    if (location.origin !== readerOrigin || parent === window) return;
    Object.defineProperty(navigator.serviceWorker, 'register', {
      configurable: true,
      value: () => Promise.reject(new DOMException('T05 iframe registration denied', 'SecurityError')),
    });
  }, { readerOrigin });
}

async function stableSession(page: Page): Promise<SessionSnapshot> {
  await expect.poll(() => readerOffline(page)).toBe('blocked');
  return { text: await page.locator('#reader-state').innerText(),
    phase: await page.locator('#reader-state').getAttribute('data-reader-phase'), offline: await readerOffline(page) };
}

async function unchangedSession(page: Page, before: SessionSnapshot): Promise<void> {
  // Let all listeners for the observed real message and their microtasks complete.
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
  expect(await stableSession(page)).toEqual(before);
  await expect(page.locator('#reader-frame')).toHaveAttribute('data-t05-session', 'original');
  await expect.poll(() => chapterText(page)).toContain('风从东边来');
  // A surviving UI label alone is insufficient: exercise the existing live port.
  await page.locator('#search-query').fill('中文');
  await page.locator('#search-book').click();
  await expect(page.locator('#search-results button').first()).toBeVisible({ timeout: 30_000 });
}

async function senderPopup(page: Page, origin: string): Promise<Page> {
  const url = `${origin}/t05-window-fixture`;
  await page.context().route(url, route => route.fulfill({ status: 200, contentType: 'text/html',
    headers: { 'content-security-policy': "default-src 'none'; frame-ancestors 'none'" },
    body: '<!doctype html><title>T05 controlled sender</title><p>Non-secret window fixture</p>' }));
  const popupPromise = page.waitForEvent('popup');
  await page.evaluate(url => { window.open(url, '_blank'); }, url);
  const popup = await popupPromise;
  await popup.waitForURL(url);
  await popup.waitForLoadState('domcontentloaded');
  expect(new URL(popup.url()).origin).toBe(origin);
  return popup;
}

async function assertHeaders(response: Response | null, side: 'app' | 'reader'): Promise<void> {
  if (!response) throw new Error('NAVIGATION_RESPONSE_MISSING');
  expect(response.status()).toBe(200);
  expect(response.fromServiceWorker()).toBe(false);
  const headers = await response.allHeaders();
  expect(headers['x-content-type-options']).toBe('nosniff');
  expect(headers['referrer-policy']).toBe('no-referrer');
  const directives = new Map(headers['content-security-policy']!.split(';').map(part => {
    const [name, ...values] = part.trim().split(/\s+/);
    return [name!, values] as const;
  }));
  expect(directives.get('default-src')).toEqual(["'none'"]);
  expect(directives.get('script-src')).toEqual(["'self'"]);
  expect(directives.get('worker-src')).toEqual(["'self'"]);
  expect(directives.get('object-src')).toEqual(["'none'"]);
  expect(directives.get('base-uri')).toEqual(["'none'"]);
  expect(directives.get('form-action')).toEqual(["'none'"]);
  expect(directives.get('frame-ancestors')).toEqual(side === 'app' ? ["'none'"] : [appOrigin]);
  expect(directives.get('frame-src')).toEqual(side === 'app' ? [readerOrigin] : ["'self'", 'blob:']);
  expect(directives.get('connect-src')).toEqual(side === 'app' ? ["'self'", 'https:', 'http://localhost:4175'] : ["'self'", 'blob:']);
}

test.describe('T05窄门禁：真实HTTP、跨源窗口与离线失败证据', () => {
  test.setTimeout(60_000);

  test('A/R实际导航响应头、精确frame-ancestors与双层sandbox', async ({ browser }) => {
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      const page = await context.newPage();
      await assertHeaders(await page.goto(`${appOrigin}/app/`), 'app');
      const standalone = await context.newPage();
      await assertHeaders(await standalone.goto(readerOrigin), 'reader');
      await standalone.close();
      await expect(page.locator('#reader-frame')).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin');
      await expect(page.locator('#open-book')).toBeEnabled();
      await page.locator('#book-file').setInputFiles(fixture);
      await page.locator('#open-book').click();
      await expect.poll(() => chapterText(page), { timeout: 30_000 }).toContain('风从东边来');
      const reader = await readerFrame(page);
      const chapters = page.frames().filter(frame => frame.url().startsWith('blob:'));
      expect(chapters.length).toBeGreaterThan(0);
      for (const chapter of chapters) {
        expect(chapter.parentFrame()).toBe(reader);
        const sandbox = await (await chapter.frameElement()).getAttribute('sandbox');
        expect(sandbox).not.toBeNull();
        expect(sandbox!.split(/\s+/)).not.toContain('allow-scripts');
      }
    } finally { await context.close(); }
  });

  test('R与真实章节访问top(A) document/indexedDB均SecurityError，只用干净实验标记', async ({ page }) => {
    await openDemo(page);
    await page.evaluate(() => new Promise<void>((resolve, reject) => {
      const request = indexedDB.open('t05-nonsecret-origin-marker', 1);
      request.onupgradeneeded = () => request.result.createObjectStore('markers');
      request.onerror = () => reject(request.error);
      request.onsuccess = () => {
        const db = request.result; const tx = db.transaction('markers', 'readwrite');
        tx.objectStore('markers').put('clean-context-only', 'marker');
        tx.oncomplete = () => { db.close(); resolve(); };
        tx.onabort = () => { db.close(); reject(tx.error); };
      };
    }));
    const reader = await readerFrame(page);
    expect(new URL(reader.url()).origin).toBe(readerOrigin);
    expect(new URL(page.url()).origin).toBe(appOrigin);
    const chapters = page.frames().filter(frame => frame.url().startsWith('blob:'));
    expect(chapters.length).toBeGreaterThan(0);
    for (const surface of [reader, ...chapters]) {
      const attempts = await surface.evaluate(() => {
        const attempt = (read: () => unknown) => {
          try { read(); return 'ACCESS_GRANTED'; } catch (error) { return error instanceof DOMException ? error.name : String(error); }
        };
        return { document: attempt(() => window.top!.document),
          indexedDB: attempt(() => window.top!.indexedDB.open('t05-nonsecret-origin-marker', 1)) };
      });
      expect(attempts).toEqual({ document: 'SecurityError', indexedDB: 'SecurityError' });
    }
    expect(await page.evaluate(() => new Promise((resolve, reject) => {
      const request = indexedDB.open('t05-nonsecret-origin-marker', 1);
      request.onerror = () => reject(request.error);
      request.onsuccess = () => {
        const db = request.result; const tx = db.transaction('markers'); const read = tx.objectStore('markers').get('marker');
        read.onsuccess = () => resolve(read.result); read.onerror = () => reject(read.error);
        tx.oncomplete = () => db.close();
      };
    }))).toBe('clean-context-only');
  });

  for (const [label, origin] of [['wrong origin', thirdOrigin], ['correct origin / wrong source', readerOrigin]] as const) {
    test(`${label}真实popup握手与offline ready不能改变已ready会话/伪造离线ready`, async ({ page, context }) => {
      await observeMessages(context);
      await rejectReaderRegistration(context);
      await openDemo(page);
      await page.locator('#reader-frame').evaluate(frame => frame.setAttribute('data-t05-session', 'original'));
      const before = await stableSession(page); const currentBuild = await buildId(page);
      const popup = await senderPopup(page, origin);
      const count = (await deliveries(page)).length;
      try {
        await popup.evaluate(({ appOrigin, currentBuild, oldBuild }) => {
          if (!window.opener) throw new Error('FIXTURE_OPENER_MISSING');
          window.opener.postMessage({ type: 'reader-ready', protocol: 1, buildId: oldBuild }, appOrigin);
          window.opener.postMessage({ type: 'offline-preparation', protocol: 1, side: 'reader', buildId: currentBuild, state: 'ready' }, appOrigin);
        }, { appOrigin, currentBuild, oldBuild });
        await expect.poll(async () => (await deliveries(page)).slice(count).filter(item => item.origin === origin && !item.readerSource).length).toBe(2);
        const received = (await deliveries(page)).slice(count).filter(item => item.origin === origin);
        expect(received.map(item => [item.type, item.buildId, item.readerSource])).toEqual([
          ['reader-ready', oldBuild, false], ['offline-preparation', currentBuild, false],
        ]);
        await unchangedSession(page, before);
      } finally { await popup.close(); }
    });
  }

  test('合法R origin且exact reader source的old-build离线ready被拒绝，迟到握手不重绑', async ({ page, context }) => {
    await observeMessages(context);
    await rejectReaderRegistration(context);
    await openDemo(page);
    await page.locator('#reader-frame').evaluate(frame => frame.setAttribute('data-t05-session', 'original'));
    const before = await stableSession(page); await buildId(page);
    const count = (await deliveries(page)).length;
    await (await readerFrame(page)).evaluate(({ appOrigin, oldBuild }) => {
      parent.postMessage({ type: 'offline-preparation', protocol: 1, side: 'reader', buildId: oldBuild, state: 'ready' }, appOrigin);
      parent.postMessage({ type: 'reader-ready', protocol: 1, buildId: oldBuild }, appOrigin);
    }, { appOrigin, oldBuild });
    await expect.poll(async () => (await deliveries(page)).slice(count).filter(item => item.buildId === oldBuild).length).toBe(2);
    expect((await deliveries(page)).slice(count).filter(item => item.buildId === oldBuild).map(item => [item.origin, item.readerSource, item.type])).toEqual([
      [readerOrigin, true, 'offline-preparation'], [readerOrigin, true, 'reader-ready'],
    ]);
    await unchangedSession(page, before);
  });

  test('路由虚构不同build的真实R bundle：A显示VERSION_MISMATCH且无章节', async ({ browser }) => {
    // Block SW only in this fresh case so a controller cannot bypass the route.
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      const page = await context.newPage();
      let changed = 0;
      await context.route(`${readerOrigin}/assets/*.js`, async route => {
        const response = await route.fetch();
        const body = await response.text();
        // Read the public manifest identity, not a hardcoded stale build or source-code assertion.
        const manifestResponse = await context.request.get(`${readerOrigin}/build-manifest.json`);
        expect(manifestResponse.ok()).toBe(true);
        const manifest = await manifestResponse.json() as { buildId: string };
        expect(manifest.buildId).not.toBe(oldBuild);
        if (!body.includes(manifest.buildId)) { await route.fulfill({ response }); return; }
        changed += 1;
        // This in-memory response fixture changes identity only. CSP and all other
        // response headers remain those of the actual server; no dist writes.
        await route.fulfill({ response, body: body.split(manifest.buildId).join(oldBuild) });
      });
      await page.goto(`${appOrigin}/app/`);
      await expect(page.locator('#reader-state')).toContainText('VERSION_MISMATCH', { timeout: 30_000 });
      expect(changed).toBeGreaterThan(0);
      await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'failed');
      await expect(page.locator('#reader-frame')).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin');
      expect(new URL((await readerFrame(page)).url()).origin).toBe(readerOrigin);
      expect(page.frames().filter(frame => frame.url().startsWith('blob:'))).toHaveLength(0);
      expect(await (await readerFrame(page)).locator('foliate-view').count()).toBe(0);
    } finally { await context.close(); }
  });

  test('R iframe真实register拒绝：A明确blocked而非offline ready，仍以异源R阅读', async ({ page, context }) => {
    await observeMessages(context);
    await rejectReaderRegistration(context);
    await openDemo(page);
    await expect.poll(() => readerOffline(page)).toBe('blocked');
    await expect.poll(async () => (await deliveries(page)).some(item => item.origin === readerOrigin && item.readerSource
      && item.type === 'offline-preparation' && item.state === 'blocked' && item.reason === 'SERVICE_WORKER_REGISTRATION_REJECTED')).toBe(true);
    const reader = await readerFrame(page);
    expect(new URL(reader.url()).origin).toBe(readerOrigin);
    expect(new URL(page.url()).origin).toBe(appOrigin);
    expect(await reader.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(false);
    await expect(page.locator('#reader-frame')).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin');
    expect(await readerOffline(page)).not.toBe('ready');
    // Online book readiness is intentionally distinct from offline capability.
    await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready');
  });
});
