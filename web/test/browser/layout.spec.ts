import { test, expect, type Page } from '@playwright/test';
import { card, clickText, epub, hashOf, next, open, save, select } from './library';

test.describe.configure({ mode: 'parallel' });
const NESTED = hashOf('nested-toc.epub');
const BOOKS = 1500;
const hashAt = (index: number): string => (index + 1).toString(16).padStart(64, '0');

/** Puts many books with covers and notes into the local library, newest last. */
async function fill(page: Page): Promise<void> {
  await page.goto('/app/');
  await expect(page.getByRole('heading', { name: '从一本 EPUB 开始' })).toBeVisible();
  await page.evaluate(async count => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => { const request = indexedDB.open('zen-read'); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
    const ws = await new Promise<string>(resolve => { const read = db.transaction('workspaces').objectStore('workspaces').getAll(); read.onsuccess = () => resolve(read.result[0].id); });
    const canvas = document.createElement('canvas'); canvas.width = 30; canvas.height = 40; canvas.getContext('2d')!.fillRect(0, 0, 30, 40);
    const cover = await new Promise<Blob>(resolve => canvas.toBlob(blob => resolve(blob!)));
    await new Promise<void>((resolve, reject) => {
      const change = db.transaction(['books', 'blobs', 'annotations'], 'readwrite'); change.oncomplete = () => resolve(); change.onerror = () => reject(change.error);
      for (let index = 0; index < count; index++) {
        const hash = (index + 1).toString(16).padStart(64, '0'), createdAt = 1000 + index;
        change.objectStore('books').put({ ws, hash, title: `测试书 ${index}`, author: '测试作者', format: 'EPUB', group: null, createdAt, location: null, progress: 0, readAt: null });
        change.objectStore('blobs').put({ ws, hash, variant: 'cover', blob: cover, digest: '', storedAt: 1 });
        change.objectStore('annotations').put({ ws, uuid: `00000000-0000-4000-8000-${index.toString(16).padStart(12, '0')}`, book: hash, type: 'highlight', cfi: 'epubcfi(/6/2!/4/2/1:0)', text: `引文 ${index}`, chapter: '', color: 'F5C842', note: '', position: 0, createdAt, updatedAt: createdAt, tags: [] });
      }
    });
    db.close();
  }, BOOKS);
  await page.reload();
}

test('千本以上的书架先画一部分，往下滚再补；搜索查全部；看完书回到原处', async ({ page }) => {
  await fill(page);
  const cards = page.locator('.card');
  await expect(cards.first()).toContainText(`测试书 ${BOOKS - 1}`);
  expect(await cards.count()).toBeLessThan(300);
  await page.getByLabel('搜索书架').fill('测试书 7');
  await expect(cards.first()).toContainText('测试书 799');
  await page.getByLabel('搜索书架').fill('测试书 1234');
  await expect(cards).toHaveCount(1);
  await page.getByLabel('搜索书架').fill('');
  await expect.poll(async () => { await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight)); return cards.count(); }, { timeout: 20_000, intervals: [50] }).toBe(BOOKS);
  await expect(card(page, hashAt(0))).toBeVisible();

  const target = card(page, hashAt(BOOKS - 400));
  await target.scrollIntoViewIfNeeded();
  await page.waitForTimeout(200);
  const top = await page.evaluate(() => window.scrollY);
  expect(top).toBeGreaterThan(1000);
  await page.getByRole('link', { name: '设置' }).click();
  await expect(page.getByRole('heading', { name: '设置' })).toBeVisible();
  await page.getByRole('link', { name: '本机' }).click();
  await expect(target).toBeInViewport();
  expect(Math.abs(await page.evaluate(() => window.scrollY) - top)).toBeLessThan(5);
});

test('笔记很多时也先画一部分，条数和搜索仍按全部算', async ({ page }) => {
  await fill(page);
  await page.getByRole('link', { name: '笔记' }).click();
  await expect(page.locator('.note').first()).toBeVisible();
  expect(await page.locator('.note').count()).toBeLessThan(300);
  await page.getByLabel('搜索笔记').fill('引文 12');
  await expect(page.locator('.note')).toHaveCount(111);
  await page.getByLabel('搜索笔记').fill('');
  await expect.poll(async () => { await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight)); return page.locator('.note').count(); }, { timeout: 20_000, intervals: [50] }).toBe(BOOKS);
});

const panel = (page: Page, side: 'left' | 'right') => page.locator(`.reader-panel.${side}`);
const tool = (page: Page, name: string) => page.locator('.reader-bar').getByRole('button', { name, exact: true });
async function local(page: Page): Promise<void> {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await open(page, NESTED);
}

test('够宽时目录和笔记各占一边，正文不少于 640；变窄只留后开的那个', async ({ page }) => {
  await page.setViewportSize({ width: 1290, height: 800 });
  await local(page);
  await expect(panel(page, 'left')).toContainText('目录');
  await tool(page, '笔记').click();
  await expect(panel(page, 'left')).toBeVisible();
  await expect(panel(page, 'right')).toContainText('还没有笔记');
  const [left, text, right] = await Promise.all([panel(page, 'left'), page.locator('.canvas'), panel(page, 'right')].map(async item => (await item.boundingBox())!));
  expect(text!.width).toBeGreaterThanOrEqual(640);
  expect(left!.x + left!.width).toBeLessThanOrEqual(text!.x);
  expect(text!.x + text!.width).toBeLessThanOrEqual(right!.x);

  // A jump in one keeps both, and search takes the place of the contents only.
  await page.locator('.toc button').nth(3).click();
  await expect(page.locator('.toc button').nth(3)).toHaveAttribute('aria-current', 'location');
  await expect(panel(page, 'right')).toBeVisible();
  await page.keyboard.press('Control+f');
  await expect(panel(page, 'left')).toContainText('书内搜索');
  await expect(panel(page, 'right')).toBeVisible();

  // Escape closes the one in use and returns to its button.
  await page.keyboard.press('Escape');
  await expect(panel(page, 'left')).toHaveCount(0);
  await expect(tool(page, '搜索')).toBeFocused();
  await expect(panel(page, 'right')).toBeVisible();
  await tool(page, '目录').click();
  await page.setViewportSize({ width: 1100, height: 800 });
  await expect(panel(page, 'right')).toHaveCount(0);
  await expect(panel(page, 'left')).toContainText('目录');
  await tool(page, '笔记').click();
  await expect(panel(page, 'left')).toHaveCount(0);
  await expect(panel(page, 'right')).toBeVisible();
});

test('点正文里的标注，旁边的笔记列表会标出那一条', async ({ page }) => {
  await page.setViewportSize({ width: 1400, height: 800 });
  await local(page);
  await tool(page, '笔记').click();
  await select(page, '#cjk', 2, 9);
  await page.getByRole('button', { name: '黄色' }).click();
  const note = panel(page, 'right').locator('.note');
  await expect(note).toHaveCount(1);
  await expect(note).not.toHaveAttribute('aria-current');
  await clickText(page, '#cjk', 4);
  await expect(page.getByTestId('mark-menu')).toBeVisible();
  await expect(note).toHaveAttribute('aria-current', 'true');
});

for (const [name, width, height, least] of [['200% 缩放', 640, 360, 250], ['400% 缩放', 320, 256, 150], ['横放的手机', 800, 360, 250]] as const) {
  test(`${name}（${width}×${height}）：不横向滚动，正文和按钮都放得下`, async ({ page }) => {
    await page.setViewportSize({ width, height });
    await local(page);
    const check = async (): Promise<void> => {
      expect(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(0);
      const outside = await page.evaluate(() => [...document.querySelectorAll('.reader button')].filter(item => { const box = item.getBoundingClientRect(); return box.width > 0 && (box.left < -1 || box.right > innerWidth + 1); }).map(item => item.textContent));
      expect(outside).toEqual([]);
    };
    await check();
    expect((await page.locator('.canvas').boundingBox())!.height).toBeGreaterThanOrEqual(least);
    for (const item of ['目录', '搜索', '笔记', '排版']) { await tool(page, item).click(); await expect(page.locator('.reader-panel')).toHaveCount(1); await check(); }
    await page.keyboard.press('Escape');
    await next(page);
  });
}

test('窄屏第一次保存时，状态文字不会把正文往下推', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 800 });
  await local(page);
  const before = await page.locator('#reader-frame').boundingBox();
  await next(page);
  await expect(save(page)).toHaveText('已保存在本机');
  expect(await page.locator('#reader-frame').boundingBox()).toEqual(before);
});
