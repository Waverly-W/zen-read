import { test, expect, chromium, type BrowserContext, type Page } from '@playwright/test';
import { createHash } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { staticCsp } from '../../scripts/serve.mjs';
import { card, hashOf, open, ready, save } from './library';

// The same dist served as an earlier release: other build id, and matching precache digests.
const earlier = '1111111111111111';
const appOrigin = 'http://localhost:4173', readerOrigin = 'http://localhost:4174';
const sha = (bytes: Buffer) => createHash('sha256').update(bytes).digest('hex');
type Files = Map<string, Buffer>;
async function release(side: 'app' | 'reader', old: boolean): Promise<Files> {
  const root = path.join(process.cwd(), 'dist', side);
  const manifest = JSON.parse(await readFile(path.join(root, 'build-manifest.json'), 'utf8')) as { buildId: string; files: Record<string, string> };
  const files: Files = new Map();
  for (const name of Object.keys(manifest.files)) files.set(name, await readFile(path.join(root, name)));
  if (!old) return files;
  let worker = files.get('sw.js')!.toString('utf8').replaceAll(manifest.buildId, earlier);
  for (const [name, bytes] of files) {
    if (name === 'sw.js' || !bytes.includes(manifest.buildId)) continue;
    const changed = Buffer.from(bytes.toString('utf8').replaceAll(manifest.buildId, earlier));
    worker = worker.replaceAll(sha(bytes), sha(changed)); files.set(name, changed);
  }
  return files.set('sw.js', Buffer.from(worker));
}
const mime: Record<string, string> = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.wasm': 'application/wasm' };

test.describe.configure({ mode: 'parallel' });
test('旧版访客升级：画布比外壳更新慢时自动等它换好，保存的书仍在', async ({ browserName }, info) => {
  test.skip(browserName !== 'chromium', '端口重映射只有 Chromium 支持');
  test.setTimeout(90_000);
  const versions = { old: { app: await release('app', true), reader: await release('reader', true) }, new: { app: await release('app', false), reader: await release('reader', false) } };
  // Not under test-results: Chrome cannot open IndexedDB below that long, non-ASCII path.
  const profile = await mkdtemp(path.join(tmpdir(), 'zen-upgrade-'));
  let live: 'old' | 'new' = 'old';
  let openGate = (): void => {};
  let gate = Promise.resolve();
  const servers = await Promise.all((['app', 'reader'] as const).map(async side => {
    const server = http.createServer(async (request, response) => {
      const url = request.url ?? '/', base = side === 'app' ? '/app/' : '/';
      const name = url === base ? 'index.html' : url.slice(base.length);
      if (side === 'reader' && live === 'new' && name !== 'sw.js') await gate;
      const bytes = versions[live][side].get(name);
      response.writeHead(bytes ? 200 : 404, { 'Cache-Control': 'no-store', 'Content-Type': mime[path.extname(name)] ?? 'application/octet-stream', 'Content-Security-Policy': staticCsp(side, appOrigin, readerOrigin, 'development') });
      response.end(bytes);
    });
    await new Promise<void>(resolve => { server.listen(0, '127.0.0.1', resolve); });
    return server;
  }));
  const [appPort, readerPort] = servers.map(server => (server.address() as AddressInfo).port);
  const visit = async (use: (page: Page) => Promise<void>): Promise<void> => {
    const context: BrowserContext = await chromium.launchPersistentContext(profile, {
      channel: info.project.use.channel, args: [`--host-resolver-rules=MAP localhost:4173 127.0.0.1:${appPort},MAP localhost:4174 127.0.0.1:${readerPort}`],
    });
    try { const page = await context.newPage(); await page.goto(`${appOrigin}/app/m0.html`); await use(page); } finally { await context.close(); }
  };
  const build = (page: Page) => page.locator('#build-status [data-key=build]');
  const offline = (page: Page) => page.locator('#build-status [data-key=offline]');
  const state = (page: Page) => page.locator('#reader-state');
  try {
    await visit(async page => {
      await expect(build(page)).toHaveAttribute('data-value', earlier);
      await page.locator('#book-file').setInputFiles(path.join(process.cwd(), 'test/fixtures/epub/nested-toc.epub'));
      await page.locator('#open-book').click();
      await expect(state(page)).toHaveAttribute('data-reader-phase', 'ready', { timeout: 20_000 });
      await page.locator('#close-book').click();
      await expect(state(page)).toContainText('已保存', { timeout: 20_000 });
      // Both cached. The reader frame made on closing the book is already served from the cache
      // ("ready") if that finished first; the page itself needs a reopen.
      await expect(offline(page)).toHaveAttribute('data-value', /^blocked\/(?:blocked|ready)$/, { timeout: 20_000 });
    });
    live = 'new'; gate = new Promise(resolve => { openGate = resolve; });
    await visit(async page => {
      await expect(build(page)).toHaveAttribute('data-value', earlier);
      await expect(offline(page)).toHaveAttribute('data-value', /^waiting\//, { timeout: 20_000 });
    });
    await visit(async page => {
      await expect(build(page)).not.toHaveAttribute('data-value', earlier);
      await expect(state(page)).toContainText('正在更新到新版本', { timeout: 20_000 });
      openGate();
      await expect(state(page)).toContainText('已恢复上次的书和位置', { timeout: 30_000 });
      await expect(page.locator('#toc button')).toHaveCount(7);
      await expect(offline(page)).toHaveAttribute('data-value', 'ready/ready', { timeout: 20_000 });
    });
  } finally { openGate(); await Promise.all(servers.map(server => new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }))); await rm(profile, { recursive: true, force: true }); }
});

test('旧版访客升级（书库）：先换好阅读器再开书，书和位置都在', async ({ browserName }, info) => {
  test.skip(browserName !== 'chromium', '端口重映射只有 Chromium 支持');
  test.setTimeout(90_000);
  const versions = { old: { app: await release('app', true), reader: await release('reader', true) }, new: { app: await release('app', false), reader: await release('reader', false) } };
  // Not under test-results: Chrome cannot open IndexedDB below that long, non-ASCII path.
  const profile = await mkdtemp(path.join(tmpdir(), 'zen-upgrade-'));
  let live: 'old' | 'new' = 'old';
  let openGate = (): void => {};
  let gate = Promise.resolve();
  const servers = await Promise.all((['app', 'reader'] as const).map(async side => {
    const server = http.createServer(async (request, response) => {
      const url = request.url ?? '/', base = side === 'app' ? '/app/' : '/';
      const name = url === base ? 'index.html' : url.slice(base.length);
      if (side === 'reader' && live === 'new' && name !== 'sw.js') await gate;
      const bytes = versions[live][side].get(name);
      response.writeHead(bytes ? 200 : 404, { 'Cache-Control': 'no-store', 'Content-Type': mime[path.extname(name)] ?? 'application/octet-stream', 'Content-Security-Policy': staticCsp(side, appOrigin, readerOrigin, 'development') });
      response.end(bytes);
    });
    await new Promise<void>(resolve => { server.listen(0, '127.0.0.1', resolve); });
    return server;
  }));
  const [appPort, readerPort] = servers.map(server => (server.address() as AddressInfo).port);
  const visit = async (use: (page: Page) => Promise<void>): Promise<void> => {
    const context: BrowserContext = await chromium.launchPersistentContext(profile, {
      channel: info.project.use.channel, args: [`--host-resolver-rules=MAP localhost:4173 127.0.0.1:${appPort},MAP localhost:4174 127.0.0.1:${readerPort}`],
    });
    try { const page = await context.newPage(); await page.goto(`${appOrigin}/app/#/settings`); await use(page); } finally { await context.close(); }
  };
  const version = (page: Page) => page.locator('code').first();
  const offline = (page: Page) => page.getByTestId('offline');
  const hash = hashOf('nested-toc.epub');
  try {
    await visit(async page => {
      await expect(version(page)).toHaveText(earlier);
      await expect(offline(page)).toHaveAttribute('data-value', 'blocked/ready', { timeout: 20_000 });
      await page.goto(`${appOrigin}/app/#/library`);
      await page.getByTestId('import').setInputFiles(path.join(process.cwd(), 'test/fixtures/epub/nested-toc.epub'));
      await open(page, hash);
      await page.locator('.toc button').nth(3).click();
      await expect(save(page)).toHaveAttribute('data-save', 'saved');
    });
    live = 'new'; gate = new Promise(resolve => { openGate = resolve; });
    await visit(async page => {
      await expect(version(page)).toHaveText(earlier);
      await expect(offline(page)).toHaveAttribute('data-value', /^waiting\//, { timeout: 20_000 });
    });
    await visit(async page => {
      await expect(version(page)).not.toHaveText(earlier);
      await page.goto(`${appOrigin}/app/#/library`);
      await card(page, hash).locator('a.open').click();
      await expect(page.getByText('正在更新阅读器')).toBeVisible({ timeout: 20_000 });
      await expect(page.getByText('其他标签页')).toBeVisible({ timeout: 12_000 });
      openGate();
      await ready(page);
      await expect(page.locator('.toc button').nth(3)).toHaveAttribute('aria-current', 'location');
    });
  } finally { openGate(); await Promise.all(servers.map(server => new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }))); await rm(profile, { recursive: true, force: true }); }
});
