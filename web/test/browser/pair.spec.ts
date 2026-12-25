import { test, expect, type Page } from '@playwright/test';
import { scan, seal } from '../fixtures/pairing/phone';
import { Cloud, PASSWORD, bookRecord, card, hashOf, rows } from './library';

test.describe.configure({ mode: 'parallel' });
const RELAY = 'http://localhost:4173/pair/v1/', BOOK = hashOf('m0.epub');
const code = async (page: Page): Promise<string> => (await page.locator('.qr').getAttribute('data-code'))!;
const send = async (page: Page, cloud: Cloud, password = PASSWORD): Promise<number> => {
  const scanned = scan(await code(page));
  return (await fetch(RELAY + scanned.session, { method: 'PUT', body: seal(scanned, { baseURL: cloud.url, folder: '', username: 'reader', password }) })).status;
};

test('扫码后和手动填写一样连接、同步；密码不落盘，刷新后可以再扫', async ({ page }) => {
  const cloud = await new Cloud().create([bookRecord(BOOK, '扫码来的书')]);
  await page.goto('/app/#/connect');
  await expect(page.locator('.qr')).toBeVisible();
  expect(await send(page, cloud)).toBe(204);
  await expect(page.locator('[data-sync=idle]')).toBeVisible({ timeout: 15_000 });
  await expect(card(page, BOOK)).toContainText('扫码来的书');
  await expect(page.getByText('账号：reader')).toBeVisible();
  for (const table of ['workspaces', 'settings']) expect(JSON.stringify(await rows(page, table))).not.toContain(PASSWORD);
  await page.reload();
  await page.locator('.unlock').getByRole('link', { name: '用手机扫码' }).click();
  await expect(page.locator('.qr')).toBeVisible();
  expect(await send(page, cloud)).toBe(204);
  await expect(page.locator('[data-sync=idle]')).toBeVisible({ timeout: 15_000 });
  await expect(page.locator('.side ul').first().getByRole('listitem')).toHaveCount(3);
});

test('扫码来的账号连不上时，错误显示在表单里，可以改了再连', async ({ page }) => {
  const cloud = await new Cloud().create([bookRecord(BOOK, '书')]);
  await page.goto('/app/#/connect');
  await expect(page.locator('.qr')).toBeVisible();
  await send(page, cloud, 'wrong');
  await expect(page.locator('#dav-password-hint')).toContainText('用户名或密码不对');
  await expect(page.getByLabel('服务器网址')).toHaveValue(cloud.url);
  await page.getByLabel('密码').fill(PASSWORD);
  await page.getByRole('button', { name: '连接并同步' }).click();
  await expect(page.locator('[data-sync=idle]')).toBeVisible({ timeout: 15_000 });
});

test('打不开的内容、离开页面、中转不可用', async ({ page }) => {
  await page.goto('/app/#/connect');
  await expect(page.locator('.qr')).toBeVisible();
  const first = scan(await code(page));
  expect((await fetch(RELAY + first.session, { method: 'PUT', body: '{}' })).status).toBe(204);
  await expect(page.locator('.pair [role=alert]')).toContainText('打不开');
  await page.getByRole('button', { name: '换一个二维码' }).click();
  await expect(page.locator('.qr')).toBeVisible();
  const second = scan(await code(page));
  expect(second.session).not.toBe(first.session);
  await page.getByRole('link', { name: '设置' }).click();
  await expect.poll(async () => (await fetch(RELAY + second.session, { method: 'PUT', body: '{}' })).status).toBe(404);
  await page.route('**/pair/v1/*', route => route.abort());
  await page.goto('/app/#/connect');
  await expect(page.locator('.pair [role=alert]')).toContainText('手动填写');
  await expect(page.getByRole('button', { name: '连接并同步' })).toBeEnabled();
});

test('用相机打开二维码链接，会看到该用应用扫码的说明', async ({ page }) => {
  await page.goto('/app/#/connect');
  await expect(page.locator('.qr')).toBeVisible();
  await page.goto(await code(page));
  await expect(page.getByRole('heading', { name: '请用 Zen Read 应用扫码' })).toBeVisible();
});
