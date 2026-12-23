import { test, expect } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { bodyText, card, epub, hashOf, next, open, ready, rows, save } from './library';

test.describe.configure({ mode: 'parallel' });
const NESTED = hashOf('nested-toc.epub'), PLAIN = hashOf('m0.epub');

test('空书架给出两个入口；导入后能读、翻页、刷新后回到原处', async ({ page }) => {
  await page.goto('/app/');
  await expect(page.getByRole('heading', { name: '从一本 EPUB 开始' })).toBeVisible();
  await expect(page.getByRole('main').getByRole('link', { name: '连接 WebDAV' })).toBeVisible();
  await page.getByTestId('import').setInputFiles([epub('nested-toc.epub'), epub('m0.epub')]);
  await expect(page.locator('.notice.ok')).toHaveCount(2);
  await expect(card(page, NESTED)).toContainText('未读');
  await page.getByTestId('import').setInputFiles(epub('m0.epub'));
  await expect(page.locator('.notice.ok')).toContainText('已在书库里');
  await expect(page.locator('.card')).toHaveCount(2);
  await open(page, NESTED);
  await next(page); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  const at = await page.getByTestId('fraction').textContent();
  await page.reload();
  await ready(page);
  await expect(page.getByTestId('fraction')).toHaveText(at!);
  await page.getByRole('button', { name: '书架' }).click();
  await expect(card(page, NESTED)).toContainText('读到');
  expect(await rows(page, 'pending')).toEqual([]);
});

test('目录跳转会保存；缩放窗口和换排版不改位置', async ({ page }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await open(page, NESTED);
  await page.locator('.toc button').nth(4).click();
  await expect(page.locator('.toc button').nth(4)).toHaveAttribute('aria-current', 'location');
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  const before = await rows(page, 'localRecords');
  await page.setViewportSize({ width: 700, height: 600 });
  await page.getByRole('button', { name: '排版' }).click();
  await page.getByRole('button', { name: '增大字号' }).click();
  await page.getByRole('radio', { name: '深色' }).check();
  await expect(page.locator('.reader')).toHaveAttribute('data-theme', 'dark');
  await page.waitForTimeout(1500);
  expect(await rows(page, 'localRecords')).toEqual(before);
  await page.reload();
  await ready(page);
  await expect(page.locator('.reader')).toHaveAttribute('data-theme', 'dark');
  await expect(page.locator('.chapter')).not.toBeEmpty();
});

test('书内搜索、键盘翻页，Esc 收起面板并把焦点还给按钮', async ({ page }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('m0.epub'));
  await open(page, PLAIN);
  await page.keyboard.press('Control+f');
  await expect(page.getByRole('searchbox', { name: '要找的文字' })).toBeFocused();
  await page.keyboard.type('搜索目标');
  await page.keyboard.press('Enter');
  await expect(page.locator('.search-status')).toContainText(/找到 \d+ 处/, { timeout: 15_000 });
  await page.locator('.hits button').first().click();
  await expect.poll(() => bodyText(page)).toContain('搜索目标');
  await page.getByRole('searchbox', { name: '要找的文字' }).fill('不存在的词语');
  await page.keyboard.press('Enter');
  await expect(page.locator('.search-status')).toContainText('没有找到', { timeout: 15_000 });
  const button = page.getByRole('button', { name: '笔记' });
  await button.click();
  await page.keyboard.press('Escape');
  await expect(page.locator('.reader-panel')).toHaveCount(0);
  await expect(button).toBeFocused();
});

test('同一本书两个标签页：后开的只读，前一个关闭后可以接手；另一本书不受影响', async ({ page, context }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles([epub('nested-toc.epub'), epub('m0.epub')]);
  await open(page, NESTED);
  const second = await context.newPage();
  await second.goto('/app/');
  await open(second, NESTED);
  await expect(save(second)).toHaveAttribute('data-save', 'readOnly');
  const before = await rows(second, 'localRecords');
  await next(second);
  await second.setViewportSize({ width: 800, height: 600 });
  await second.waitForTimeout(1200);
  expect(await rows(second, 'localRecords')).toEqual(before);
  const third = await context.newPage();
  await third.goto('/app/');
  await open(third, PLAIN);
  await expect(save(third)).not.toHaveAttribute('data-save', 'readOnly');
  await second.getByRole('button', { name: '已关闭另一页，在这里保存' }).click();
  await expect(second.locator('.reader-notices')).toContainText('还在被另一个标签页使用');
  await page.close();
  await second.getByRole('button', { name: '已关闭另一页，在这里保存' }).click();
  await expect(save(second)).toHaveAttribute('data-save', 'saved');
  expect(await rows(second, 'localRecords')).not.toEqual(before);
});

test('没有 Web Locks 时能读但不保存', async ({ page, context }) => {
  await context.addInitScript(() => { Object.defineProperty(navigator, 'locks', { value: undefined, configurable: true }); delete (Navigator.prototype as { locks?: unknown }).locks; });
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('m0.epub'));
  await open(page, PLAIN);
  await expect(save(page)).toHaveAttribute('data-save', 'readOnly');
});

test('存储写满：明确提示没有保存，可复制或下载位置，恢复后能重新保存', async ({ page }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await open(page, NESTED);
  await page.evaluate(() => { const put = IDBObjectStore.prototype.put; Object.assign(window, { restorePut: () => { IDBObjectStore.prototype.put = put; } }); IDBObjectStore.prototype.put = () => { throw new DOMException('full', 'QuotaExceededError'); }; });
  await next(page);
  await expect(page.locator('.reader-notices [role=alert]')).toContainText('存储空间满了');
  await expect(save(page)).toHaveAttribute('data-save', 'failed');
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: '下载位置' }).click();
  // The file name depends on the system locale; the content is what matters.
  expect(readFileSync(await (await download).path(), 'utf8')).toMatch(/读到 .*%[\s\S]*epubcfi\(/);
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.getByRole('button', { name: '不保存，回到书架' })).toBeVisible();
  await page.evaluate(() => (window as unknown as { restorePut(): void }).restorePut());
  await page.getByRole('button', { name: '重新保存' }).click();
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
});

test('导入坏文件说明原因；从书库删除要确认', async ({ page }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles([{ name: '假书.epub', mimeType: 'application/epub+zip', buffer: Buffer.from('not a zip') }, { name: 'm0.epub', mimeType: 'application/epub+zip', buffer: readFileSync(epub('m0.epub')) }]);
  await expect(page.locator('.notice.error')).toContainText('假书.epub：不是有效的 EPUB 文件');
  await expect(page.locator('.card')).toHaveCount(1);
  await page.getByRole('button', { name: /的更多操作/ }).click();
  await page.getByRole('button', { name: '从书库删除…' }).click();
  await page.getByRole('button', { name: '删除这本书' }).click();
  await expect(page.getByRole('heading', { name: '从一本 EPUB 开始' })).toBeVisible();
  expect(await rows(page, 'blobs')).toEqual([]);
});

test('试验版存的那本书和位置会搬进本机书库', async ({ page }) => {
  await page.goto('/app/m0.html');
  await page.locator('#book-file').setInputFiles(epub('nested-toc.epub'));
  await expect(page.locator('#open-book')).toBeEnabled({ timeout: 30_000 });
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready', { timeout: 30_000 });
  await page.locator('#toc button').nth(3).click();
  await expect(page.locator('#toc button').nth(3)).toHaveAttribute('aria-current', 'location');
  await page.locator('#close-book').click();
  await expect(page.locator('#reader-state')).toContainText('已保存', { timeout: 20_000 });
  await page.goto('/app/');
  await expect(card(page, NESTED)).toContainText('已开始');
  await open(page, NESTED);
  await expect(page.locator('.toc button').nth(3)).toHaveAttribute('aria-current', 'location');
});

test('窄屏和放大时不横向滚动，面板盖在正文上', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 700 });
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  const overflow = () => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  await expect(card(page, NESTED)).toBeVisible();
  expect(await overflow()).toBeLessThanOrEqual(0);
  for (const place of ['#/connect', '#/settings']) { await page.goto(`/app/${place}`); await expect(page.locator('h1')).toBeVisible(); expect(await overflow()).toBeLessThanOrEqual(0); }
  await page.goto('/app/');
  await open(page, NESTED);
  await expect(page.locator('.reader-panel')).toHaveCount(0);
  const width = await page.locator('#reader-frame').evaluate(frame => frame.clientWidth);
  await page.getByRole('button', { name: '目录' }).click();
  await expect(page.locator('.reader-panel')).toBeVisible();
  expect(await page.locator('#reader-frame').evaluate(frame => frame.clientWidth)).toBe(width);
  await page.locator('.toc button').nth(2).click();
  await expect(page.locator('.reader-panel')).toHaveCount(0);
  expect(await overflow()).toBeLessThanOrEqual(0);
});

test('关掉所有标签页后断网重开，书架和书都能用', async ({ page, context }) => {
  const offline = (target: typeof page) => target.getByTestId('offline');
  await page.goto('/app/#/settings');
  await expect(offline(page)).toHaveAttribute('data-value', 'blocked/ready', { timeout: 25_000 });
  await page.reload();
  await expect(offline(page)).toHaveAttribute('data-value', 'ready/ready', { timeout: 15_000 });
  await expect(offline(page)).toHaveText('可断网使用');
  await page.goto('/app/#/library');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await expect(card(page, NESTED)).toBeVisible();
  await page.close();
  await context.setOffline(true);
  const cold = await context.newPage();
  await cold.goto('/app/');
  await open(cold, NESTED);
  await next(cold);
  await expect(save(cold)).toHaveAttribute('data-save', 'saved');
  // The address now names the book, so a reload asks for /app/#/read/….
  await cold.reload();
  await ready(cold);
  await cold.goto('/app/#/settings');
  await cold.reload();
  await expect(cold.getByTestId('offline')).toBeVisible();
});
