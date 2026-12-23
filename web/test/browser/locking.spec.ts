import { test, expect } from '@playwright/test';
import path from 'node:path';

test('真实同源双tab只有一个writer，read-only清除不写入IDB', async ({ page, context }) => {
  await page.goto('/app/m0.html');
  await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
  const second = await context.newPage();
  await second.goto('/app/m0.html');
  await expect(second.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'read-only');
  await second.locator('#clear-book').click();
  await expect(second.locator('#reader-state')).toContainText('另一个标签页正在使用，这里不能清除');
  await page.close();
  await second.reload();
  await expect(second.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
});

test('没有Web Locks API仍能真实阅读但不可保存或清除', async ({ page, context }) => {
  await context.addInitScript(() => { Object.defineProperty(navigator, 'locks', { value: undefined, configurable: true }); });
  await page.goto('/app/m0.html');
  await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'read-only');
  await page.locator('#book-file').setInputFiles(path.join(process.cwd(), 'test/fixtures/epub/m0.epub'));
  await page.locator('#open-book').click();
  await expect.poll(async () => {
    const chapterFrames = page.frames().filter(frame => frame.url().startsWith('blob:'));
    return (await Promise.all(chapterFrames.map(frame => frame.locator('body').innerText().catch(() => '')))).join('\n');
  }, { timeout: 30_000 }).toContain('风从东边来');
  await page.locator('#clear-book').click();
  await expect(page.locator('#reader-state')).toContainText('另一个标签页正在使用，这里不能清除');
  const stored = await page.evaluate(() => new Promise<unknown>((resolve, reject) => {
    const open = indexedDB.open('zen-read-m0-demo', 1);
    open.onerror = () => reject(open.error);
    open.onsuccess = () => { const read = open.result.transaction('books').objectStore('books').get('demo'); read.onsuccess = () => { open.result.close(); resolve(read.result); }; read.onerror = () => reject(read.error); };
  }));
  expect(stored).toBeUndefined();
});
