import { test, expect, type Page } from '@playwright/test';
import { bookRecord, card, clickText, Cloud, connect, epub, hashOf, open, ready, rec, rows, select } from './library';

test.describe.configure({ mode: 'parallel' });
const NESTED = hashOf('nested-toc.epub');
const menu = (page: Page) => page.getByTestId('mark-menu');
type Mark = { uuid: string; type: string; cfi: string; text: string; color: string; note: string };
const marks = (page: Page) => rows<Mark>(page, 'annotations');
async function local(page: Page): Promise<void> {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await open(page, NESTED);
}
const phoneNote = (id: string, at: number, extra = {}) => rec('annotation', id, at, { book: NESTED, type: 'HIGHLIGHT', cfi: 'epubcfi(/6/2!/4/4[cjk],/1:2,/1:9)', text: '用于真实阅读验', chapter: '序', color: 'F6C945', position: 0.3, createdAt: at, note: '手机写的', ...extra });

test('划线、改样式、写笔记、删除；刷新后还在', async ({ page }) => {
  await local(page);
  const text = await select(page, '#cjk', 2, 9), at = await page.getByTestId('fraction').textContent();
  await menu(page).getByRole('button', { name: '绿色' }).click();
  await expect(menu(page)).toHaveCount(0);
  expect(await marks(page)).toMatchObject([{ type: 'highlight', color: '7CCB8B', text, note: '' }]);
  await page.reload(); await ready(page);
  await expect(async () => { await clickText(page, '#cjk', 4); await expect(menu(page).getByRole('button', { name: '绿色' })).toHaveAttribute('aria-pressed', 'true', { timeout: 800 }); }).toPass();
  await menu(page).getByRole('button', { name: '下划线' }).click();
  await expect.poll(() => marks(page)).toMatchObject([{ type: 'underline', color: '7CCB8B' }]);
  await expect(menu(page)).toHaveCount(0);
  await expect(async () => { await clickText(page, '#cjk', 4); await expect(menu(page)).toBeVisible({ timeout: 800 }); }).toPass();
  await menu(page).getByRole('button', { name: '写笔记' }).click();
  await page.getByLabel('笔记内容').fill('我的想法');
  await page.keyboard.press('Escape');
  await expect(page.getByRole('alert')).toContainText('还没有保存');
  await page.getByRole('dialog').getByRole('button', { name: '保存笔记' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await expect(page.locator('.note')).toContainText('我的想法');
  await page.getByRole('button', { name: '编辑笔记' }).click();
  await page.getByRole('button', { name: '删除标注' }).click();
  await expect(page.getByRole('dialog')).toContainText('我的想法');
  await page.getByRole('dialog').getByRole('button', { name: '删除标注' }).click();
  await expect(page.locator('.note')).toHaveCount(0);
  expect(await marks(page)).toEqual([]);
  await expect(page.getByTestId('fraction')).toHaveText(at!);
});

test('双击选词不翻页；Esc 和点空白先关菜单；放弃的笔记不会留下标注', async ({ page }) => {
  await local(page);
  const at = await page.getByTestId('fraction').textContent();
  await clickText(page, '#cjk', 12, 2);
  await expect(menu(page)).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(menu(page)).toHaveCount(0);
  await expect(page.locator('.reader-panel')).toBeVisible();
  await select(page, '#cjk', 2, 9);
  await menu(page).getByRole('button', { name: '写笔记' }).click();
  await page.getByLabel('笔记内容').fill('不要了');
  await page.goBack();
  await expect(page.getByRole('alert')).toContainText('还没有保存');
  await expect(page.locator('.reader')).toHaveAttribute('data-phase', 'ready');
  await page.getByLabel('笔记内容').fill('还是不要了');
  await page.getByRole('dialog').getByRole('button', { name: '关闭' }).click();
  await page.getByRole('button', { name: '放弃修改' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(await marks(page)).toEqual([]);
  await expect(page.getByTestId('fraction')).toHaveText(at!);
});

test('书签可加可删；没有存进去时撤回并说明', async ({ page }) => {
  await local(page);
  const button = page.getByRole('button', { name: '书签' });
  await button.click();
  await expect(button).toHaveAttribute('aria-pressed', 'true');
  expect(await marks(page)).toMatchObject([{ type: 'bookmark' }]);
  await page.reload(); await ready(page);
  await expect(button).toHaveAttribute('aria-pressed', 'true');
  await button.click();
  await expect(button).toHaveAttribute('aria-pressed', 'false');
  expect(await marks(page)).toEqual([]);
  await page.evaluate(() => { const put = IDBObjectStore.prototype.put; IDBObjectStore.prototype.put = function (...args) { if (this.name === 'annotations') throw new DOMException('full', 'QuotaExceededError'); return put.apply(this, args); }; });
  await button.click();
  await expect(page.getByRole('alert')).toContainText('书签没有保存');
  await expect(button).toHaveAttribute('aria-pressed', 'false');
});

test('笔记存不进去：文字还在，可以重试', async ({ page }) => {
  await local(page);
  await select(page, '#cjk', 2, 9);
  await menu(page).getByRole('button', { name: '写笔记' }).click();
  await page.evaluate(() => { const put = IDBObjectStore.prototype.put; (window as any).restore = () => { IDBObjectStore.prototype.put = put; }; IDBObjectStore.prototype.put = function (...args) { if (this.name === 'annotations') throw new DOMException('full', 'QuotaExceededError'); return put.apply(this, args); }; });
  await page.getByLabel('笔记内容').fill('别丢了');
  await page.getByRole('button', { name: '保存笔记' }).click();
  await expect(page.getByRole('alert')).toContainText('没有保存');
  await expect(page.getByLabel('笔记内容')).toHaveValue('别丢了');
  expect(await marks(page)).toEqual([]);
  await page.evaluate(() => (window as any).restore());
  await page.getByRole('button', { name: '保存笔记' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(await marks(page)).toMatchObject([{ note: '别丢了' }]);
});

test('和手机双向同步：网页改的手机收到，手机删的网页消失，删过的不复活，标签不改', async ({ page }) => {
  const cloud = new Cloud(); await cloud.book('nested-toc.epub');
  const tags = rec('annotationtags', 'n1', 2000, { tags: ['重点'] });
  await cloud.create([bookRecord(NESTED, '云端的书'), tags, phoneNote('n1', 2000), phoneNote('n2', 2000, { cfi: 'epubcfi(/6/2!/4/4[cjk],/1:10,/1:12)', note: '第二条' })]);
  await connect(page, cloud);
  await page.getByRole('link', { name: '笔记' }).click();
  await expect(page.locator('.note')).toHaveCount(2);
  await page.locator('.note-row', { hasText: '手机写的' }).getByRole('button', { name: '编辑笔记' }).click();
  await page.getByLabel('笔记内容').fill('网页改的');
  await page.getByRole('button', { name: '保存笔记' }).click();
  await page.locator('.side a[href*=account]').first().click();
  await expect(page.locator('[data-sync=idle]')).toContainText('1 处修改待同步');
  await page.getByRole('button', { name: '立即同步' }).click();
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
  const [edited] = await cloud.published();
  expect(edited).toMatchObject({ kind: 'annotation', id: 'n1', deleted: false, data: { note: '网页改的', type: 'HIGHLIGHT', createdAt: 2000 } });
  expect(JSON.stringify(edited)).not.toContain('重点');
  await cloud.segment([{ ...rec('annotation', 'n2', 3000), deleted: true }]);
  await page.getByRole('button', { name: '立即同步' }).click();
  await expect.poll(async () => (await marks(page)).map(item => item.uuid)).toEqual(['n1']);
  await open(page, NESTED);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await page.getByRole('button', { name: '编辑笔记' }).click();
  await page.getByRole('button', { name: '删除标注' }).click();
  await page.getByRole('dialog').getByRole('button', { name: '删除标注' }).click();
  await page.getByRole('button', { name: '书架' }).click(); // leaving a book synchronizes
  await expect.poll(async () => (await cloud.published()).some(item => item.id === 'n1' && item.deleted), { timeout: 15_000 }).toBe(true);
  await cloud.segment([phoneNote('n1', Date.now() + 1e9, { note: '更晚的旧设备' })]);
  await expect(page.locator('[data-sync=idle]')).toContainText('已同步');
  await cloud.set({ clearLog: true });
  await page.getByRole('button', { name: '立即同步' }).click();
  await expect.poll(async () => (await cloud.log()).some(line => line.startsWith('GET') && line.includes('/log/'))).toBe(true);
  await expect(page.locator('[data-sync=idle]')).toContainText('已同步');
  expect(await marks(page)).toEqual([]);
});

test('另一个标签页正在写这本书：这里只能复制，笔记页说明原因', async ({ page, context }) => {
  await local(page);
  await select(page, '#cjk', 2, 9);
  await menu(page).getByRole('button', { name: '黄色' }).click();
  const second = await context.newPage();
  await second.goto('/app/'); await open(second, NESTED);
  await select(second, '#cjk', 10, 14);
  await expect(menu(second).getByRole('button')).toHaveText(['复制']);
  await expect(second.getByRole('button', { name: '书签' })).toHaveAttribute('aria-disabled', 'true');
  await second.getByRole('button', { name: '书架' }).click();
  await second.getByRole('link', { name: '笔记' }).click();
  await second.getByRole('button', { name: '编辑笔记' }).click();
  await second.getByLabel('笔记内容').fill('两边一起写');
  await second.getByRole('button', { name: '保存笔记' }).click();
  await expect(second.getByRole('alert')).toContainText('没有保存');
  await expect(second.getByLabel('笔记内容')).toHaveValue('两边一起写');
  await page.getByRole('button', { name: '书架' }).click();
  await expect(card(page, NESTED)).toBeVisible();
  await second.getByRole('button', { name: '保存笔记' }).click();
  await expect(second.locator('.note')).toContainText('两边一起写');
});
