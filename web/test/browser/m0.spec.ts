import { test, expect, type BrowserContext, type Frame, type Page, type TestInfo } from '@playwright/test';
import path from 'node:path';

const fixture = (name: string) => path.join(process.cwd(), 'test/fixtures/epub', name);

async function renderedChapter(page: Page): Promise<string> {
  const chapters = page.frames().filter(frame => frame.url().startsWith('blob:'));
  const text = await Promise.all(chapters.map(frame => frame.locator('body').innerText()));
  return text.join('\n');
}
// Read the existing engine's real chapter location; do not create a second reader
// or seed a CFI. Use the engine's own parser/collapse for range → canonical point.
async function chapterPointCfi(page: Page): Promise<{ raw: string; point: string; isPoint: boolean }> {
  const element = await page.locator('#reader-frame').elementHandle();
  const frame = await element?.contentFrame();
  if (!frame) throw new Error('REAL_READER_FRAME_MISSING');
  return frame.evaluate(async modulePath => {
    const reader = Reflect.get(globalThis, 'reader') as { view?: { lastLocation?: { cfi?: string } } } | undefined;
    const raw = reader?.view?.lastLocation?.cfi;
    if (!raw) throw new Error('REAL_CHAPTER_LOCATION_MISSING');
    // This module belongs to the browser's deployed R origin, not the Node test
    // module graph; dynamic loading intentionally exercises the cold cached asset.
    const cfi = await import(modulePath) as {
      collapse(value: string, toEnd?: boolean): string;
      parse(value: string): { parent?: unknown };
    };
    const point = cfi.collapse(raw);
    return { raw, point, isPoint: !cfi.parse(point).parent && cfi.collapse(point, true) === point };
  }, '/engine/src/epubcfi.js');
}


async function prepareBothOrigins(page: Page): Promise<void> {
  await page.goto('/app/m0.html');
  await waitForSwActivation(page);
  const reader = await page.context().newPage();
  await reader.goto('http://localhost:4174/');
  await waitForSwActivation(reader);
  await reader.reload();
  await waitForSwController(reader);
  expect(await reader.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
  await closePageAndWait(reader);
  await page.reload();
  await waitForSwController(page);
  expect(await page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
  await expectReaderControlled(page);
}

async function closePageAndWait(page: Page): Promise<void> {
  const closed = page.waitForEvent('close');
  await page.close();
  await closed;
}

async function waitForSwActivation(target: Page | Frame): Promise<void> {
  await target.evaluate(async () => {
    const registration = await navigator.serviceWorker.getRegistration();
    if (!registration || registration.scope !== new URL('./', location.href).href) throw new Error('SW_SCOPE_MISSING_OR_MISMATCH');
    let resolve!: () => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<void>((onResolve, onReject) => { resolve = onResolve; reject = onReject; });
    const observed = new Set<ServiceWorker>();
    const snapshot = () => ({ url: location.href, scope: registration.scope, installing: registration.installing?.state, waiting: registration.waiting?.state, active: registration.active?.state, controller: navigator.serviceWorker.controller?.state });
    const cleanup = () => { clearTimeout(timer); registration.removeEventListener('updatefound', inspect); for (const worker of observed) worker.removeEventListener('statechange', inspect); };
    const inspect = () => {
      for (const worker of [registration.installing, registration.waiting, registration.active]) {
        if (worker && !observed.has(worker)) { observed.add(worker); worker.addEventListener('statechange', inspect); }
      }
      if (registration.active?.state === 'activated' && !registration.installing && !registration.waiting) { cleanup(); resolve(); }
      else if ([...observed].some(worker => worker.state === 'redundant') && !registration.active) { cleanup(); reject(new Error(`SW_ACTIVATION_REDUNDANT ${JSON.stringify(snapshot())}`)); }
    };
    const timer = setTimeout(() => { cleanup(); reject(new Error(`SW_ACTIVATION_BLOCKED ${JSON.stringify(snapshot())}`)); }, 15_000);
    registration.addEventListener('updatefound', inspect);
    inspect();
    await promise;
  });
}

async function waitForSwController(target: Page | Frame): Promise<void> {
  await target.evaluate(async () => {
    const registration = await navigator.serviceWorker.getRegistration();
    let resolve!: () => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<void>((onResolve, onReject) => { resolve = onResolve; reject = onReject; });
    let changes = 0;
    const cleanup = () => { clearTimeout(timer); navigator.serviceWorker.removeEventListener('controllerchange', changed); };
    const inspect = () => {
      const controller = navigator.serviceWorker.controller;
      if (controller && controller.state === 'activated' && controller === registration?.active && registration.scope === new URL('./', location.href).href) { cleanup(); resolve(); }
    };
    const changed = () => { changes++; inspect(); };
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error(`SW_CONTROL_BLOCKED ${JSON.stringify({ url: location.href, scope: registration?.scope, active: registration?.active?.state, installing: registration?.installing?.state, waiting: registration?.waiting?.state, controller: navigator.serviceWorker.controller?.state, changes })}`));
    }, 10_000);
    navigator.serviceWorker.addEventListener('controllerchange', changed);
    inspect();
    await promise;
  });
}

async function expectReaderControlled(page: Page): Promise<void> {
  await waitForSwController(page);
  await expect(page.locator('#reader-frame')).toHaveAttribute('src', 'http://localhost:4174/');
  const element = await page.locator('#reader-frame').elementHandle();
  const reader = await element?.contentFrame();
  if (!reader) throw new Error('REAL_READER_FRAME_MISSING');
  await reader.waitForURL('http://localhost:4174/', { waitUntil: 'load' });
  await waitForSwController(reader);
  expect(await reader.evaluate(() => navigator.serviceWorker.controller?.state)).toBe('activated');
}

type ColdObservation = { at: number; page: number; type: string; url: string; detail?: string };
const coldObservations = new WeakMap<BrowserContext, ColdObservation[]>();
function observeColdContext(context: BrowserContext): ColdObservation[] {
  const observations: ColdObservation[] = [];
  coldObservations.set(context, observations);
  let nextPage = 0;
  const observe = (page: Page) => {
    const id = nextPage++;
    const record = (type: string, url = page.url(), detail?: string) => {
      observations.push({ at: Date.now(), page: id, type, url, ...(detail ? { detail: detail.slice(0, 2000) } : {}) });
      if (observations.length > 128) observations.shift();
    };
    record('page');
    page.on('frameattached', frame => record('frameattached', frame.url()));
    page.on('framenavigated', frame => record('framenavigated', frame.url()));
    page.on('framedetached', frame => record('framedetached', frame.url()));
    page.on('pageerror', error => record('pageerror', page.url(), error.stack ?? error.message));
    page.on('close', () => record('close'));
    page.on('crash', () => record('crash'));
  };
  context.pages().forEach(observe);
  context.on('page', observe);
  return observations;
}

async function captureColdEvidence(context: BrowserContext, testInfo: TestInfo, observations: ColdObservation[]): Promise<void> {
  const states: unknown[] = [];
  for (const [index, page] of context.pages().entries()) {
    for (const frame of page.frames().filter(frame => /^http:\/\/localhost:417[34]\//.test(frame.url()))) {
      try {
        states.push(await frame.evaluate(async () => {
          const registration = await navigator.serviceWorker.getRegistration();
          return { url: location.href, readyState: document.readyState, readerPhase: document.querySelector<HTMLElement>('#reader-state')?.dataset.readerPhase, scope: registration?.scope, installing: registration?.installing?.state, waiting: registration?.waiting?.state, active: registration?.active?.state, controller: navigator.serviceWorker.controller?.state };
        }));
      } catch (error) { states.push({ url: frame.url(), captureError: String(error) }); }
    }
    try { await testInfo.attach(`cold-page-${index}`, { body: await page.screenshot({ timeout: 3000 }), contentType: 'image/png' }); }
    catch (error) { states.push({ url: page.url(), screenshotError: String(error) }); }
  }
  await testInfo.attach('cold-lifecycle-evidence', { body: JSON.stringify({ errors: testInfo.errors, observations, states }, null, 2), contentType: 'application/json' });
}

test.describe('M0真实双源阅读切片（不等于全部T04合同已验收）', () => {
  test.afterEach(async ({ context }, testInfo) => {
    const observations = coldObservations.get(context);
    if (observations && testInfo.status !== testInfo.expectedStatus) await captureColdEvidence(context, testInfo, observations);
  });
  test('File→真实章节iframe文字/图片→目录搜索样式→关闭保存', async ({ page }) => {
    await page.goto('/app/m0.html');
    await expect(page.locator('#build-status [data-key=build]')).toHaveAttribute('data-value', /^[0-9a-f]{16}$/);
    await expect(page.locator('#reader-frame')).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin');
    await page.locator('#book-file').setInputFiles(fixture('m0.epub'));
    await page.locator('#open-book').click();
    await expect.poll(() => renderedChapter(page), { timeout: 30_000 }).toContain('风从东边来');
    await expect.poll(async () => {
      for (const frame of page.frames().filter(frame => frame.url().startsWith('blob:'))) {
        if (await frame.locator('img').evaluateAll(images => images.some(image => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0))) return true;
      }
      return false;
    }, { timeout: 30_000 }).toBe(true);
    await expect(page.locator('#toc button')).toHaveCount(1);
    await page.locator('#toc button').click();
    await page.locator('#search-query').fill('中文');
    await page.locator('#search-book').click();
    await expect(page.locator('#search-results button').first()).toBeVisible({ timeout: 30_000 });
    await page.locator('#search-results button').first().click();
    await page.locator('#theme').selectOption('dark');
    await page.locator('#close-book').click();
    await expect(page.locator('#reader-state')).toContainText('已关闭，位置已保存', { timeout: 30_000 });
    await page.locator('#open-book').click();
    await expect.poll(() => renderedChapter(page), { timeout: 30_000 }).toContain('风从东边来');
  });

  test('双源受控后保存，关闭全部页，断网新页恢复演示书', async ({ page, context }) => {
    observeColdContext(context);
    await prepareBothOrigins(page);
    await page.locator('#book-file').setInputFiles(fixture('m0.epub'));
    await page.locator('#open-book').click();
    await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready', { timeout: 30_000 });
    await expect.poll(() => renderedChapter(page), { timeout: 30_000 }).toContain('风从东边来');
    await page.locator('#theme').selectOption('dark');
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => requestAnimationFrame(() => resolve())))));
    const before = await chapterPointCfi(page);
    expect(before.raw).toMatch(/^epubcfi\(.+\)$/);
    expect(before.isPoint).toBe(true);
    await page.locator('#close-book').click();
    await expect(page.locator('#reader-state')).toContainText('已关闭，位置已保存', { timeout: 30_000 });
    const savedCfi = await page.evaluate(() => new Promise<string>((resolve, reject) => {
      const request = indexedDB.open('zen-read-m0-demo', 1);
      request.onerror = () => reject(request.error);
      request.onsuccess = () => {
        const db = request.result; const tx = db.transaction('books');
        const read = tx.objectStore('books').get('demo');
        read.onsuccess = () => {
          if (typeof read.result?.cfi !== 'string' || !read.result.cfi) reject(new Error('SAVED_REAL_CFI_MISSING'));
          else resolve(read.result.cfi);
        };
        read.onerror = () => reject(read.error);
        tx.oncomplete = () => db.close();
      };
    }));
    // Saved value is non-null and exactly the real chapter's collapsed point.
    expect(savedCfi).toBe(before.point);
    for (const openPage of context.pages()) await closePageAndWait(openPage);
    expect(context.pages()).toHaveLength(0);
    await context.setOffline(true);
    const reopened = await context.newPage();
    await reopened.goto('http://localhost:4173/app/m0.html');
    await expectReaderControlled(reopened);
    await expect(reopened.locator('#reader-state')).toContainText('已恢复上次的书和位置', { timeout: 30_000 });
    await expect(reopened.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready');
    await expect(reopened.locator('#reader-state')).toHaveAttribute('data-open-mode', 'cold-restore');
    await expect.poll(() => renderedChapter(reopened), { timeout: 30_000 }).toContain('风从东边来');
    const restored = await chapterPointCfi(reopened);
    expect(restored.isPoint).toBe(true);
    expect(restored.point).toBe(savedCfi);
    // This single-page fixture may restore its starting point; it demonstrates
    // this book's persistence/restoration chain, not pagination performance.
    await expect(reopened.locator('#theme')).toHaveValue('dark');
    await expect(reopened.locator('#reader-state')).toContainText('已恢复上次的书和位置');
    await context.setOffline(false);
  });
});
