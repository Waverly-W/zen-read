import { test, expect } from '@playwright/test';
import path from 'node:path';

for (const scenario of [
  { mode: 'false', state: 'denied', text: '未获持久化授权' },
  { mode: 'reject', state: 'error', text: 'REQUEST_FAILED' },
  { mode: 'missing', state: 'unsupported', text: '持久化 API 不可用' },
] as const) {
  test(`M0持久化${scenario.mode}：仅点击请求，不清数据且真实阅读可用`, async ({ page, context }) => {
    await context.addInitScript(mode => {
      if (location.origin !== 'http://localhost:4173') return;
      Reflect.set(window, '__persistenceCalls', 0);
      Object.defineProperty(navigator, 'storage', { configurable: true, value: mode === 'missing' ? {} : {
        persisted: async () => false,
        persist: async () => {
          Reflect.set(window, '__persistenceCalls', Number(Reflect.get(window, '__persistenceCalls')) + 1);
          if (mode === 'reject') throw new Error('private-provider-data');
          return false;
        },
      } });
    }, scenario.mode);
    await page.goto('/app/m0.html');
    const state = page.locator('#persistence-state');
    await expect(state).toHaveAttribute('data-state', scenario.mode === 'missing' ? 'unsupported' : 'unknown');
    expect(await page.evaluate(() => Reflect.get(window, '__persistenceCalls'))).toBe(0);
    // Only clean, test-owned markers: no user data and no production schema changes.
    await page.evaluate(async () => {
      const promise = new Promise<void>((resolve, reject) => {
        const request = indexedDB.open('m0-persistence-test-marker', 1);
        request.onupgradeneeded = () => request.result.createObjectStore('markers');
        request.onerror = () => reject(request.error);
        request.onsuccess = () => {
          const db = request.result;
          const tx = db.transaction('markers', 'readwrite');
          tx.objectStore('markers').put('keep', 'clean-marker');
          tx.oncomplete = () => { db.close(); resolve(); };
          tx.onabort = () => { db.close(); reject(tx.error); };
        };
      });
      await promise;
      const cache = await caches.open('m0-persistence-test-marker');
      await cache.put('/persistence-clean-marker', new Response('keep'));
    });
    await page.locator('#request-persistence').click();
    await expect(state).toHaveAttribute('data-state', scenario.state);
    await expect(state).toContainText(scenario.text);
    await expect(state).not.toContainText('private-provider-data');
    expect(await page.evaluate(() => Reflect.get(window, '__persistenceCalls'))).toBe(scenario.mode === 'missing' ? 0 : 1);
    await page.locator('#book-file').setInputFiles(path.join(process.cwd(), 'test/fixtures/epub/m0.epub'));
    await page.locator('#open-book').click();
    await expect.poll(async () => {
      const chapters = page.frames().filter(frame => frame.url().startsWith('blob:'));
      return (await Promise.all(chapters.map(frame => frame.locator('body').innerText().catch(() => '')))).join('\n');
    }, { timeout: 30_000 }).toContain('风从东边来');
    const markers = await page.evaluate(async () => {
      const promise = new Promise<unknown>((resolve, reject) => {
        const request = indexedDB.open('m0-persistence-test-marker', 1);
        request.onerror = () => reject(request.error);
        request.onsuccess = () => {
          const db = request.result;
          const tx = db.transaction('markers');
          const read = tx.objectStore('markers').get('clean-marker');
          read.onsuccess = () => resolve(read.result);
          read.onerror = () => reject(read.error);
          tx.oncomplete = () => db.close();
        };
      });
      const idb = await promise;
      const cache = await caches.open('m0-persistence-test-marker');
      return { idb, cache: await (await cache.match('/persistence-clean-marker'))?.text() };
    });
    expect(markers).toEqual({ idb: 'keep', cache: 'keep' });
    await expect(state).toHaveAttribute('data-state', scenario.state);
  });
}
