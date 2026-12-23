import { test, expect, type Page } from '@playwright/test';
import path from 'node:path';

const fixture = path.join(process.cwd(), 'test/fixtures/epub/nested-toc.epub');
async function open(page: Page): Promise<void> {
  await page.goto('/app/m0.html');
  await expect(page.locator('#open-book')).toBeEnabled({ timeout: 30_000 });
  await page.locator('#book-file').setInputFiles(fixture);
  await page.locator('#open-book').click();
  await expect(page.locator('#reader-state')).toHaveAttribute('data-reader-phase', 'ready', { timeout: 30_000 });
}
async function visibleText(page: Page): Promise<string> {
  const texts = await Promise.all(page.frames().filter(frame => frame.url().startsWith('blob:')).map(frame => frame.locator('body').innerText().catch(() => '')));
  return texts.join('\n');
}
const current = (page: Page) => page.locator('#toc [aria-current]');

test('宽屏目录在正文旁，分级显示，同名章节只标当前那一个', async ({ page }) => {
  await page.goto('/app/m0.html');
  const width = () => page.locator('#reader-frame').evaluate(frame => frame.clientWidth);
  const before = await width();
  await expect(page.locator('.toc-empty')).toBeVisible();
  await open(page);
  expect(await width()).toBe(before);
  await expect(page.locator('.toc-empty')).toBeHidden();
  await expect(page.locator('#toc button')).toHaveCount(7);
  await expect(page.locator('#toc span')).toHaveText('正文');
  await expect(current(page)).toHaveText('序');
  const notes = page.locator('#toc button', { hasText: '开复解读' });
  await notes.nth(1).click();
  await expect.poll(() => visibleText(page)).toContain('解读2号内容');
  await expect(current(page)).toHaveCount(1);
  await expect(notes.nth(1)).toHaveAttribute('aria-current', 'location');
  const panel = (await page.locator('#toc-panel').boundingBox())!, frame = (await page.locator('#reader-frame').boundingBox())!;
  expect(panel.x + panel.width).toBeLessThanOrEqual(frame.x);

  // Hiding the panel relays the page out; the reader stays in the same chapter.
  await page.locator('#toc-close').click();
  await expect(page.locator('#toc-panel')).toBeHidden();
  await expect(page.locator('#toc-toggle')).toBeFocused();
  expect(await width()).toBeGreaterThan(before);
  await expect.poll(() => visibleText(page)).toContain('解读2号内容');
  await page.locator('#turn-next').click();
  await expect(page.locator('#toc button', { hasText: '第3部' })).toHaveAttribute('aria-current', 'location');

  await page.locator('#close-book').click();
  await expect(page.locator('#reader-state')).toContainText('已关闭，位置已保存', { timeout: 30_000 });
  await expect(page.locator('#toc button')).toHaveCount(0);
});

test('窄屏目录默认收起，选中章节或按 Esc 后收回，页面不横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 800 });
  await open(page);
  const toggle = page.locator('#toc-toggle'), panel = page.locator('#toc-panel');
  await expect(panel).toBeHidden();
  const width = await page.locator('#reader-frame').evaluate(frame => frame.clientWidth);
  await toggle.click();
  await expect(panel).toBeVisible();
  await expect(toggle).toHaveAttribute('aria-expanded', 'true');
  await expect(current(page)).toBeFocused();
  expect(await page.locator('#reader-frame').evaluate(frame => frame.clientWidth)).toBe(width);
  await page.keyboard.press('Escape');
  await expect(panel).toBeHidden();
  await expect(toggle).toBeFocused();
  await toggle.click();
  await page.locator('#toc button', { hasText: '开复解读' }).nth(2).click();
  await expect(panel).toBeHidden();
  await expect.poll(() => visibleText(page)).toContain('解读3号内容');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('离线状态用文字说明，首次缓存后刷新即可断网使用', async ({ page }) => {
  await page.goto('/app/m0.html');
  const summary = page.locator('#offline-summary');
  await expect(summary).toHaveText('已缓存，刷新后可断网使用', { timeout: 30_000 });
  await page.reload();
  await expect(summary).toHaveText('可断网使用', { timeout: 30_000 });
  await expect(page.locator('#build-status [data-key=offline]')).toHaveAttribute('data-value', 'ready/ready');
  await page.locator('details.panel > summary').click();
  const rows = await page.locator('#build-status > div').evaluateAll(nodes => nodes.map(node => { const box = node.getBoundingClientRect(); return [box.top, box.bottom]; }));
  for (let i = 1; i < rows.length; i++) expect(rows[i]![0]).toBeGreaterThanOrEqual(rows[i - 1]![1]!);
});
