import { test, expect } from '@playwright/test';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Cloud, PASSWORD, bodyText, bookRecord, card, connect, epub, hashOf, next, open, ready, rec, rows, save, sha, unlock } from './library';

// Every test has its own cloud folder and browser profile.
test.describe.configure({ mode: 'parallel' });
const NESTED = hashOf('nested-toc.epub'), PLAIN = hashOf('m0.epub');
const note = (id: string, book: string, cfi: string, text: string) => rec('annotation', id, 2000, { book, type: 'HIGHLIGHT', cfi, text, chapter: '第一章', color: 'F6C945', note: '我的想法', position: 0.1, createdAt: 2000 });
const PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==';
const NOTE = '11111111-1111-4111-8111-111111111111', SECRET = '22222222-2222-4222-8222-222222222222';
const syncNow = (page: import('@playwright/test').Page) => page.getByRole('button', { name: '立即同步' }).click();

test('连接、下载、阅读，进度写回云端；书和标注不改动', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书'), rec('annotationtags', NOTE, 1, { tags: ['重点'] }), rec('futurekind', 'x', 5, { any: 1 })]);
  await cloud.put(`ZenRead/v1/covers/${hash}`, Buffer.from(PNG, 'base64'));
  const before = await cloud.names();
  await connect(page, cloud);
  await expect(card(page, hash).locator('img.cover')).toHaveJSProperty('naturalWidth', 1);
  expect(await cloud.names()).toEqual(before);
  await expect(card(page, hash)).toHaveAttribute('data-availability', 'remote');
  await open(page, hash);
  await next(page); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await expect(save(page)).toContainText('待同步');
  await page.getByRole('button', { name: '书架' }).click();
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
  const [mine] = await cloud.published();
  expect(mine).toMatchObject({ kind: 'progress', id: hash, deleted: false });
  expect(mine!.data!.progress).toBeGreaterThan(0);
  await expect(page.locator('[data-sync=idle]')).toContainText('已同步');
  expect(await rows(page, 'pending')).toEqual([]);
  expect((await cloud.names()).some(name => name.includes('.part'))).toBe(false);
  await expect(card(page, hash)).toHaveAttribute('data-availability', 'ready');
});

test('密码不落盘：刷新后要重输，已下载的书不连接也能读，离线期间的进度重连后上传', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash);
  await page.reload();
  await ready(page);
  await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.locator('[data-sync=disconnected]')).toContainText('1 本书的进度待同步');
  const stored = await page.evaluate(async secret => {
    const found: string[] = [];
    for (const area of [localStorage, sessionStorage]) if (JSON.stringify(area).includes(secret)) found.push('storage');
    const db = await new Promise<IDBDatabase>(resolve => { const request = indexedDB.open('zen-read'); request.onsuccess = () => resolve(request.result); });
    for (const name of db.objectStoreNames) if (JSON.stringify(await new Promise(resolve => { const read = db.transaction(name).objectStore(name).getAll(); read.onsuccess = () => resolve(read.result); })).includes(secret)) found.push(name);
    db.close(); return found;
  }, PASSWORD);
  expect(stored).toEqual([]);
  await unlock(page);
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
});

test('云端已有更靠后的进度：从那里继续；往回读也能胜出', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash);
  await page.locator('.toc button').nth(5).click();
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await page.getByRole('button', { name: '书架' }).click();
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
  const far = (await cloud.published())[0]!;
  // The phone's clock is ahead and it read the same place later.
  await cloud.segment([{ ...far, device: 'phone', updatedAt: Date.now() + 3_600_000 }]);
  await syncNow(page);
  await expect(page.locator('[data-sync=idle]')).toBeVisible();
  await open(page, hash);
  await expect(page.locator('.toc button').nth(5)).toHaveAttribute('aria-current', 'location');
  await page.locator('.toc button').nth(1).click();
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await page.getByRole('button', { name: '书架' }).click();
  await expect.poll(async () => (await cloud.published()).length, { timeout: 15_000 }).toBe(2);
  const latest = (await cloud.published()).sort((a, b) => b.updatedAt - a.updatedAt)[0]!;
  expect(latest.updatedAt).toBeGreaterThan(Date.now() + 3_500_000);
  expect(latest.data!.progress as number).toBeLessThan(far.data!.progress as number);
});

test('私密书和它的笔记不出现；读到一半被设为私密会关闭并删掉文件', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub'), secret = await cloud.book('m0.epub');
  await cloud.create([bookRecord(hash, '公开的书'), bookRecord(secret, '私密的书'), rec('bookhidden', secret, 1, { hidden: true }), note(NOTE, hash, 'epubcfi(/6/2!/4/2,/1:0,/1:1)', '公开的引文'), note(SECRET, secret, 'epubcfi(/6/2!/4/2,/1:0,/1:1)', '私密的引文')]);
  await connect(page, cloud);
  await expect(page.locator('.card')).toHaveCount(1);
  await page.getByRole('link', { name: '笔记' }).click();
  await expect(page.locator('.note')).toHaveCount(1);
  await expect(page.locator('.note')).toContainText('公开的引文');
  await page.getByRole('searchbox', { name: '搜索笔记' }).fill('私密');
  await expect(page.locator('.empty')).toContainText('没有找到');
  await page.goBack();
  await open(page, hash);
  await cloud.segment([rec('bookhidden', hash, 5000, { hidden: true })]);
  await page.evaluate(() => { window.dispatchEvent(new Event('online')); });
  await expect(page.getByText('这本书不在书架上')).toBeVisible({ timeout: 15_000 });
  await expect(page.locator('#reader-frame')).toHaveCount(0);
  expect((await rows(page, 'blobs')).length).toBe(0);
});

test('标注按引文显示在正文旁，点笔记能跳过去', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash);
  await page.locator('.toc button').nth(5).click();
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  const cfi = (await rows<{ location: string }>(page, 'books'))[0]!.location;
  await page.locator('.toc button').nth(0).click();
  await expect(page.locator('.toc button').nth(0)).toHaveAttribute('aria-current', 'location');
  await cloud.segment([note(NOTE, hash, cfi, '远处的引文')]);
  await page.evaluate(() => { window.dispatchEvent(new Event('online')); });
  await page.getByRole('button', { name: '笔记' }).click();
  await page.locator('.note', { hasText: '远处的引文' }).click({ timeout: 15_000 });
  await page.getByRole('button', { name: '目录' }).click();
  await expect(page.locator('.toc button').nth(5)).toHaveAttribute('aria-current', 'location');
  expect((await cloud.published()).every(item => item.kind === 'progress')).toBe(true);
});

test('坏分段、较新版本、列表中断：停止上传，书架保持原样并说明原因', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await cloud.put(`ZenRead/v1/log/${'0'.repeat(64)}.json`, 'broken');
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.locator('[data-sync=failed]')).toContainText('损坏的同步文件', { timeout: 15_000 });
  await expect(page.locator('[data-sync=failed]')).toContainText('1 本书的进度待同步');
  await cloud.put(`ZenRead/v1/log/${'0'.repeat(64)}.json`, null);
  const newer = await cloud.segment([], 2);
  await syncNow(page);
  await expect(page.locator('[data-sync=failed]')).toContainText('更新版本');
  await cloud.put(newer, null);
  await cloud.set({ faults: [{ method: 'PROPFIND', path: 'log', status: 207 }] });
  await syncNow(page);
  await expect(page.locator('[data-sync=failed]')).toContainText('不完整');
  expect(await cloud.published()).toEqual([]);
  await expect(page.locator('.card')).toHaveCount(1);
  await syncNow(page);
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
});

test('改名成功但回应丢了：保留待同步，下次从云端认出，不重复上传', async ({ page }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await cloud.set({ faults: [{ method: 'MOVE', drop: 'after', times: 9 }] });
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.locator('[data-sync=failed]')).toContainText('连不上', { timeout: 15_000 });
  expect(await rows(page, 'pending')).not.toEqual([]);
  await cloud.set({ clearLog: true, faults: [] });
  await syncNow(page);
  await expect(page.locator('[data-sync=idle]')).toContainText('已同步');
  expect(await rows(page, 'pending')).toEqual([]);
  expect((await cloud.log()).filter(line => line.startsWith('PUT'))).toEqual([]);
  expect(await cloud.published()).toHaveLength(1);
});

test('手机先传记录后传文件：不显示成功，文件到了再下载；内容不对不保存', async ({ page }) => {
  const cloud = new Cloud();
  await cloud.create([bookRecord(NESTED, '还没传完的书'), bookRecord(PLAIN, '坏文件的书'), bookRecord('c'.repeat(64), '一本 PDF', 'PDF')]);
  await cloud.put(`ZenRead/v1/books/${PLAIN}.epub`, 'wrong bytes');
  await connect(page, cloud);
  await expect(card(page, 'c'.repeat(64))).toContainText('PDF 暂不支持');
  await expect(card(page, 'c'.repeat(64)).locator('a')).toHaveCount(0);
  await card(page, NESTED).locator('a.open').click();
  await expect(page.getByRole('alert')).toContainText('云端还没有这本书的文件');
  await page.getByRole('link', { name: '回到书架' }).click();
  await expect(card(page, NESTED)).toHaveAttribute('data-availability', 'missing');
  await card(page, PLAIN).locator('a.open').click();
  await expect(page.getByRole('alert')).toContainText('与原书不一致');
  expect(await rows(page, 'blobs')).toEqual([]);
  await cloud.book('nested-toc.epub');
  await page.getByRole('link', { name: '回到书架' }).click();
  await open(page, NESTED);
  expect((await rows<{ hash: string }>(page, 'blobs')).map(item => item.hash)).toEqual([NESTED]);
});

test('两个账号和本机书互不串；切换时迟到的响应不写进别的账号；移除只删自己的', async ({ page }) => {
  const first = new Cloud(), second = new Cloud(), hash = await first.book('nested-toc.epub');
  await second.book('nested-toc.epub');
  await first.create([bookRecord(hash, '甲的书')]); await second.create([bookRecord(hash, '乙的书')]);
  await page.goto('/app/');
  await page.getByTestId('import').setInputFiles(epub('nested-toc.epub'));
  await expect(page.locator('.card')).toHaveCount(1);
  const localURL = page.url();
  await connect(page, first);
  const firstURL = page.url();
  expect(await first.published()).toEqual([]);
  await expect(card(page, hash)).toHaveAttribute('data-availability', 'remote');
  await open(page, hash); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await first.set({ faults: [{ method: 'PROPFIND', path: 'log', delay: 1500 }] });
  await page.goto('/app/#/connect'); // same page: the first account's sync is still waiting
  await page.getByLabel('服务器网址').fill(second.url);
  await page.getByLabel('用户名').fill('other');
  await page.getByLabel('密码').fill(PASSWORD);
  await page.getByRole('button', { name: '连接并同步' }).click();
  await expect(card(page, hash)).toContainText('乙的书', { timeout: 15_000 });
  await expect(card(page, hash)).toContainText('未读');
  await expect(card(page, hash)).toHaveAttribute('data-availability', 'remote');
  await expect.poll(() => first.published(), { timeout: 15_000 }).toHaveLength(1);
  expect(await second.published()).toEqual([]);
  expect((await second.log()).some(line => /^(PUT|MOVE)/.test(line))).toBe(false);
  await page.goto('/app/#/settings');
  await page.locator('.account').first().getByRole('button', { name: '从浏览器移除…' }).click();
  await page.getByRole('button', { name: '移除账号' }).click();
  await expect(page.locator('.account')).toHaveCount(1);
  await page.goto(firstURL);
  await expect(page.getByText('找不到这个书库')).toBeVisible();
  await page.goto(localURL);
  await expect(card(page, hash)).toContainText('未读');
  expect(await first.published()).toHaveLength(1);
});

test('分页目录读全；限流后不再发请求；密码错误和没有 CORS 都说清楚', async ({ page }) => {
  const cloud = new Cloud();
  await cloud.create([bookRecord(NESTED, '第一段的书')]);
  for (let index = 0; index < 6; index++) await cloud.segment([bookRecord(sha(`book ${index}`), `第 ${index} 本`)]);
  await cloud.set({ pageSize: 2 });
  await connect(page, cloud);
  await expect(page.locator('.card')).toHaveCount(7);
  await cloud.set({ faults: [{ method: 'GET', path: 'manifest', status: 429, headers: { 'Retry-After': '600' } }] });
  await syncNow(page);
  await expect(page.locator('[data-sync=failed]')).toContainText('服务器要求暂停请求');
  await cloud.set({ clearLog: true });
  await syncNow(page);
  await page.reload();
  await unlock(page);
  await expect(page.locator('.unlock [role=alert]')).toContainText('后可以重试');
  expect(await cloud.log()).toEqual([]);

  await page.goto('/app/#/connect');
  const other = new Cloud(); await other.create([]);
  await page.getByLabel('服务器网址').fill(other.url);
  await page.getByLabel('用户名').fill('reader');
  await page.getByLabel('密码').fill('wrong');
  await page.getByRole('button', { name: '连接并同步' }).click();
  await expect(page.getByText('用户名或密码不对')).toBeVisible();
  await expect(page.getByLabel('密码')).toBeFocused();
  await other.set({ cors: false });
  await page.getByLabel('密码').fill(PASSWORD);
  await page.getByRole('button', { name: '连接并同步' }).click();
  await expect(page.getByRole('alert')).toContainText('CORS');
  await expect(page.getByText('Access-Control-Allow-Origin')).toBeVisible();
});

test('断网时能读已下载的书，联网后自动补传', async ({ page, context }) => {
  const cloud = new Cloud(), hash = await cloud.book('nested-toc.epub');
  await cloud.create([bookRecord(hash, '云端的书')]);
  await connect(page, cloud);
  await open(page, hash);
  await context.setOffline(true);
  await next(page); await next(page);
  await expect(save(page)).toHaveAttribute('data-save', 'saved');
  await page.getByRole('button', { name: '书架' }).click();
  await expect(page.locator('[data-sync=failed]')).toContainText('连不上', { timeout: 15_000 });
  await open(page, hash);
  await expect.poll(() => bodyText(page)).not.toBe('');
  await context.setOffline(false);
  await expect.poll(() => cloud.published(), { timeout: 15_000 }).toHaveLength(1);
});

test('同步中途密码失效：停下来重新要密码，已有的书还在', async ({ page }) => {
  const cloud = new Cloud();
  await cloud.create([bookRecord(NESTED, '云端的书')]);
  await connect(page, cloud);
  await cloud.set({ faults: [{ method: 'GET', path: 'manifest', status: 401 }] });
  await syncNow(page);
  await expect(page.locator('[data-sync=disconnected]')).toContainText('用户名或密码不对');
  await expect(page.locator('.card')).toHaveCount(1);
  await unlock(page);
  await expect(page.locator('[data-sync=idle]')).toContainText('已同步');
});

test('读得懂 Android 应用真正写出的同步数据', async ({ page }) => {
  // Written by the app's own SyncEngine; the CLI and the app test against the same files.
  const root = path.join(process.cwd(), '../cli/test/fixtures/interop'), cloud = new Cloud();
  for (const name of readdirSync(root, { recursive: true, withFileTypes: true })) if (name.isFile()) { const file = path.join(name.parentPath, name.name); await cloud.put(path.relative(root, file), readFileSync(file)); }
  const before = await cloud.names();
  await connect(page, cloud);
  await expect(page.locator('.card')).toHaveCount(1);
  await expect(page.locator('.card')).toContainText('白鲸记');
  await expect(page.locator('.card')).toContainText('Herman Melville');
  await expect(page.locator('.card')).toContainText('读到 60%');
  await page.getByRole('link', { name: '笔记' }).click();
  await expect(page.locator('.note')).toHaveCount(1);
  expect(await cloud.names()).toEqual(before);
});
