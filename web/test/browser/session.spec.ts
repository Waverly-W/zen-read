import { test, expect, type Page } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import path from 'node:path';

async function openDemo(page: Page): Promise<void> {
  await page.goto('/app/m0.html');
  await page.locator('#book-file').setInputFiles(path.join(process.cwd(), 'test/fixtures/epub/m0.epub'));
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready', { timeout: 30_000 });
}
async function snapshot(page: Page): Promise<{ name: string; cfi: string | null }> {
  return page.evaluate(() => new Promise((resolve, reject) => {
    const open = indexedDB.open('zen-read-m0-demo', 1); open.onerror = () => reject(open.error);
    open.onsuccess = () => { const read = open.result.transaction('books').objectStore('books').get('demo'); read.onsuccess = () => { const record = read.result; open.result.close(); resolve({ name: record.file.name, cfi: record.cfi }); }; read.onerror = () => reject(read.error); };
  }));
}

test('active A拒绝换B不污染保存身份，新session B不继承A的坏CFI', async ({ page }) => {
  await openDemo(page);
  const bytes = await readFile(path.join(process.cwd(), 'test/fixtures/epub/m0.epub'));
  await page.locator('#book-file').setInputFiles({ name: 'B.epub', mimeType: 'application/epub+zip', buffer: bytes });
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toContainText('READER_ALREADY_OPENED');
  await page.locator('#close-book').click();
  await expect(page.locator('#reader-state')).toContainText('已关闭');
  expect((await snapshot(page)).name).toBe('m0.epub');
  await page.evaluate(() => new Promise<void>((resolve, reject) => {
    const open = indexedDB.open('zen-read-m0-demo', 1); open.onerror = () => reject(open.error);
    open.onsuccess = () => { const tx = open.result.transaction('books', 'readwrite'); const store = tx.objectStore('books'); const read = store.get('demo'); read.onsuccess = () => store.put({ ...read.result, cfi: 'not-an-epub-cfi' }); tx.oncomplete = () => { open.result.close(); resolve(); }; tx.onabort = () => reject(tx.error); };
  }));
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready');
  await page.locator('#close-book').click();
  await expect(page.locator('#reader-state')).toContainText('已关闭');
  const saved = await snapshot(page); expect(saved.name).toBe('B.epub'); expect(saved.cfi).not.toBe('not-an-epub-cfi');
});

test('重复同步close click只有一次重建，租约可释放并被另tab获得', async ({ page, context }) => {
  await openDemo(page);
  await page.locator('#close-book').evaluate(button => { button.dispatchEvent(new MouseEvent('click')); button.dispatchEvent(new MouseEvent('click')); });
  await expect(page.locator('#reader-state')).toContainText('已关闭');
  await expect(page.locator('#reader-frame')).toHaveCount(1);
  await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
  await page.close();
  const other = await context.newPage(); await other.goto('/app/m0.html'); await expect(other.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
});

test('保存事务abort时close不重建frame也不释放仍有用的writer', async ({ page, context }) => {
  await openDemo(page);
  await page.locator('#reader-frame').evaluate(frame => frame.setAttribute('data-original', 'yes'));
  await page.evaluate(() => { const original = IDBObjectStore.prototype.put; IDBObjectStore.prototype.put = function (...args) { const request = original.apply(this, args); request.addEventListener('success', () => this.transaction.abort(), { once: true }); return request; }; });
  await page.locator('#close-book').click();
  await expect(page.locator('#reader-state')).toContainText('关闭失败');
  await expect(page.locator('#reader-frame')).toHaveAttribute('data-original', 'yes');
  await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
  const other = await context.newPage(); await other.goto('/app/m0.html'); await expect(other.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'read-only');
});
