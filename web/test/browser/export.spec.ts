import { test, expect, type Page } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { bookRecord, bodyText, card, Cloud, connect, epub, hashOf, open, rec, rows, select } from './library';

test.describe.configure({ mode: 'parallel' });
const NESTED = hashOf('nested-toc.epub');
async function saved(page: Page, click: () => Promise<void>): Promise<{ name: string; path: string }> {
  const [download] = await Promise.all([page.waitForEvent('download'), click()]);
  return { name: download.suggestedFilename(), path: await download.path() };
}
async function mark(page: Page, note: string): Promise<void> {
  await select(page, '#cjk', 2, 9);
  await page.getByTestId('mark-menu').getByRole('button', { name: '写笔记' }).click();
  await page.getByLabel('笔记内容').fill(note);
  await page.getByRole('button', { name: '保存笔记' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
}

test('本机书库：导出 Markdown，备份后清空，打开备份能读，再合并回来', async ({ page }) => {
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await open(page, NESTED); await mark(page, '备份里的笔记');
  await page.getByRole('button', { name: '书架' }).click();
  await page.getByRole('link', { name: '笔记' }).click();
  const markdown = await saved(page, () => page.getByRole('button', { name: /的笔记导出为 Markdown/ }).click());
  expect(markdown.name).toMatch(/\.md$/);
  const text = await readFile(markdown.path, 'utf8');
  expect(text).toContain('> 用于真实阅读验\n\n备份里的笔记');
  expect(text).not.toContain((await rows<{ uuid: string }>(page, 'annotations'))[0]!.uuid);

  await page.getByRole('link', { name: '设置' }).click();
  const backup = await saved(page, () => page.getByRole('button', { name: '下载备份' }).click());
  expect(backup.name).toMatch(/^Zen Read 备份 \d{4}-\d\d-\d\d\.zip$/);
  await page.getByRole('link', { name: '本机' }).click();
  await card(page, NESTED).getByRole('button').click();
  await page.getByRole('button', { name: '从书库删除…' }).click();
  await page.getByRole('button', { name: '删除这本书' }).click();
  await expect(page.locator('.card')).toHaveCount(0);

  await page.getByRole('link', { name: '设置' }).click();
  await page.getByTestId('restore').setInputFiles({ name: '坏的.zip', mimeType: 'application/zip', buffer: (await readFile(backup.path)).subarray(100) });
  await expect(page.getByRole('alert')).toContainText('坏的.zip');
  await page.getByTestId('restore').setInputFiles(backup.path);
  await expect(page.locator('.backup-bar')).toContainText('只能查看');
  await open(page, NESTED);
  await expect.poll(() => bodyText(page)).toContain('真实阅读验收');
  await select(page, '#cjk', 10, 14);
  await expect(page.getByTestId('mark-menu').getByRole('button')).toHaveText(['复制']);
  await page.getByRole('button', { name: '书架' }).click();
  await page.getByRole('button', { name: /合并到/ }).click();
  await page.getByRole('dialog').getByRole('button', { name: '合并', exact: true }).click();
  await expect(page.locator('.backup-bar')).toContainText('已合并');
  await page.getByRole('button', { name: '移除备份…' }).click();
  await page.getByRole('dialog').getByRole('button', { name: '移除备份' }).click();
  await expect(page.locator('.backup-bar')).toHaveCount(0);
  await expect(card(page, NESTED)).toHaveAttribute('data-availability', 'ready');
  await page.getByRole('link', { name: '笔记' }).click();
  await expect(page.locator('.note')).toContainText('备份里的笔记');
});

test('账号里有没同步的修改：移除前备份，重连后合并并上传；私密书不在备份里', async ({ page }) => {
  const cloud = new Cloud(), secret = 'd'.repeat(64); await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(NESTED, '云端的书'), bookRecord(secret, '绝密书名'), rec('bookhidden', secret, 2000, { hidden: true })]);
  await connect(page, cloud);
  await open(page, NESTED);
  await cloud.set({ faults: [{ method: 'PUT', status: 500, times: 99 }] });
  await mark(page, '还没上传的');
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.locator('[data-sync=failed]')).toBeVisible({ timeout: 15_000 });
  await page.getByRole('link', { name: '设置' }).click();
  await page.getByRole('button', { name: '从浏览器移除…' }).click();
  await expect(page.getByRole('dialog')).toContainText('还没有同步');
  const backup = await saved(page, () => page.getByRole('dialog').getByRole('button', { name: '下载备份' }).click());
  const bytes = (await readFile(backup.path)).toString('utf8');
  expect(bytes).toContain('还没上传的');
  for (const hidden of ['绝密书名', secret, 'fixture-only-password']) expect(bytes).not.toContain(hidden);
  await page.getByRole('button', { name: '移除账号' }).click();
  await expect(page.locator('.account')).toHaveCount(0);
  expect(await cloud.published()).toEqual([]);
  await page.getByTestId('restore').setInputFiles(backup.path);
  await expect(page.locator('.backup-bar')).toContainText('先连接原来的 WebDAV 账号');
  await expect(card(page, NESTED)).toHaveAttribute('data-availability', 'absent');
  await cloud.set({ faults: [] });
  await connect(page, cloud);
  await page.locator('.side a', { hasText: '备份 ' }).click();
  await page.getByRole('button', { name: /合并到/ }).click();
  await page.getByRole('dialog').getByRole('button', { name: '合并', exact: true }).click();
  await expect(page.locator('.backup-bar')).toContainText('已合并');
  await expect.poll(async () => (await cloud.published()).filter(item => item.kind === 'annotation'), { timeout: 15_000 }).toMatchObject([{ data: { note: '还没上传的' } }]);
});
