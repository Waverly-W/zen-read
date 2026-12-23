import { test, expect, type Page } from '@playwright/test';
import http from 'node:http';
import { readFile } from 'node:fs/promises';
import path from 'node:path';

type Status = { buildId: string; side: string; complete: boolean };
async function controllerStatus(page: Page): Promise<Status> {
  return page.evaluate(() => new Promise<Status>((resolve, reject) => {
    const controller = navigator.serviceWorker.controller;
    if (!controller) { reject(new Error('NO_CONTROLLER')); return; }
    const channel = new MessageChannel(); const nonce = crypto.randomUUID();
    const timeout = setTimeout(() => reject(new Error('STATUS_TIMEOUT')), 5000);
    channel.port1.onmessage = event => { if (event.data?.nonce !== nonce) return; clearTimeout(timeout); channel.port1.close(); resolve(event.data as Status); };
    controller.postMessage({ protocol: 1, type: 'offline-status-query', nonce }, [channel.port2]);
  }));
}

async function waitForActivation(page: Page): Promise<void> {
  await page.evaluate(async () => {
    const registration = await navigator.serviceWorker.getRegistration();
    if (!registration || registration.scope !== new URL('./', location.href).href) throw new Error('SW_SCOPE_MISSING_OR_MISMATCH');
    let resolve!: () => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<void>((onResolve, onReject) => { resolve = onResolve; reject = onReject; });
    const observed = new Set<ServiceWorker>();
    const snapshot = () => ({ url: location.href, scope: registration.scope, installing: registration.installing?.state, waiting: registration.waiting?.state, active: registration.active?.state, controller: navigator.serviceWorker.controller?.state });
    const cleanup = () => { clearTimeout(timer); registration.removeEventListener('updatefound', inspect); for (const worker of observed) worker.removeEventListener('statechange', inspect); };
    const inspect = () => {
      for (const worker of [registration.installing, registration.waiting, registration.active]) {
        if (worker && !observed.has(worker)) { observed.add(worker); worker.addEventListener('statechange', inspect); }
      }
      if (registration.active?.state === 'activated' && !registration.installing && !registration.waiting) { cleanup(); resolve(); }
      else if ([...observed].some(worker => worker.state === 'redundant') && !registration.active) { cleanup(); reject(new Error(`SW_ACTIVATION_REDUNDANT ${JSON.stringify(snapshot())}`)); }
    };
    const timer = setTimeout(() => { cleanup(); reject(new Error(`SW_ACTIVATION_BLOCKED ${JSON.stringify(snapshot())}`)); }, 15_000);
    registration.addEventListener('updatefound', inspect);
    inspect();
    await promise;
  });
}

async function waitForController(page: Page): Promise<void> {
  await page.evaluate(async () => {
    const registration = await navigator.serviceWorker.getRegistration();
    let resolve!: () => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<void>((onResolve, onReject) => { resolve = onResolve; reject = onReject; });
    let changes = 0;
    const cleanup = () => { clearTimeout(timer); navigator.serviceWorker.removeEventListener('controllerchange', changed); };
    const inspect = () => {
      const controller = navigator.serviceWorker.controller;
      if (controller && controller.state === 'activated' && controller === registration?.active && registration.scope === new URL('./', location.href).href) { cleanup(); resolve(); }
    };
    const changed = () => { changes++; inspect(); };
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error(`SW_CONTROL_BLOCKED ${JSON.stringify({ url: location.href, scope: registration?.scope, active: registration?.active?.state, installing: registration?.installing?.state, waiting: registration?.waiting?.state, controller: navigator.serviceWorker.controller?.state, changes })}`));
    }, 10_000);
    navigator.serviceWorker.addEventListener('controllerchange', changed);
    inspect();
    await promise;
  });
}

// A controlled HTTP lifecycle fixture serves the actual compiled T04 worker and exact
// resource bytes. Its second worker changes only version identity, not a production
// build/deployment. Reader handshake/version compatibility is tested separately.
for (const side of ['app', 'reader'] as const) test(`${side}真实SW：多页waiting、全部关闭后自然升级、坏摘要不破坏旧缓存`, async ({ browser }) => {
  const root = path.join(process.cwd(), 'dist', side);
  const base = side === 'app' ? '/app/' : '/';
  const manifest = JSON.parse(await readFile(path.join(root, 'build-manifest.json'), 'utf8')) as { buildId: string; files: Record<string, string> };
  const originalWorker = await readFile(path.join(root, 'sw.js'), 'utf8');
  const nextBuild = manifest.buildId === 'aaaaaaaaaaaaaaaa' ? 'bbbbbbbbbbbbbbbb' : 'aaaaaaaaaaaaaaaa';
  let version = manifest.buildId; let corrupt = false;
  const server = http.createServer((request, response) => {
    void (async () => {
      const pathname = new URL(request.url ?? '/', 'http://localhost').pathname;
      if (pathname === `${base}harness`) { response.writeHead(200, { 'Content-Type': 'text/html', 'Cache-Control': 'no-store' }); response.end('<!doctype html><title>T04 lifecycle fixture</title><p>受控生命周期实验</p>'); return; }
      if (pathname === `${base}sw.js`) { response.writeHead(200, { 'Content-Type': 'text/javascript', 'Cache-Control': 'no-store' }); response.end(originalWorker.split(manifest.buildId).join(version)); return; }
      const relative = pathname.startsWith(base) ? pathname.slice(base.length) : '';
      if (!Object.hasOwn(manifest.files, relative)) { response.writeHead(404); response.end(); return; }
      const bytes = corrupt && relative === 'index.html' ? Buffer.from('digest mismatch fixture') : await readFile(path.join(root, relative));
      response.writeHead(200, { 'Cache-Control': 'no-store', 'Content-Type': relative.endsWith('.js') ? 'text/javascript' : 'application/octet-stream' }); response.end(bytes);
    })().catch(error => { response.writeHead(500); response.end(String(error)); });
  });
  await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve));
  const address = server.address(); if (!address || typeof address === 'string') throw new Error('FIXTURE_SERVER_ADDRESS');
  const origin = `http://localhost:${address.port}`;
  const context = await browser.newContext();
  try {
    const first = await context.newPage(); await first.goto(`${origin}${base}harness`);
    await first.evaluate(async base => { await navigator.serviceWorker.register(`${base}sw.js`, { scope: base }); }, base);
    await waitForActivation(first);
    await first.reload(); await waitForController(first);
    expect(await controllerStatus(first)).toMatchObject({ buildId: manifest.buildId, side, complete: true });
    const second = await context.newPage(); await second.goto(`${origin}${base}harness`);
    await waitForController(second);
    expect(await controllerStatus(second)).toMatchObject({ buildId: manifest.buildId, side, complete: true });
    version = nextBuild;
    await first.evaluate(async () => { await (await navigator.serviceWorker.getRegistration())?.update(); });
    await expect.poll(() => first.evaluate(async () => Boolean((await navigator.serviceWorker.getRegistration())?.waiting)), { timeout: 30_000 }).toBe(true);
    expect((await controllerStatus(first)).buildId).toBe(manifest.buildId);
    expect((await controllerStatus(second)).buildId).toBe(manifest.buildId);
    await Promise.all(context.pages().map(page => page.close()));
    const fresh = await context.newPage(); await fresh.goto(`${origin}${base}harness`);
    await waitForActivation(fresh);
    // No claim: a document opened during activation needs a navigation after activation.
    await fresh.reload();
    await waitForController(fresh);
    await expect.poll(async () => (await controllerStatus(fresh)).buildId).toBe(nextBuild);
    expect(await controllerStatus(fresh)).toMatchObject({ buildId: nextBuild, side, complete: true });
    corrupt = true; version = 'cccccccccccccccc';
    await fresh.evaluate(async () => { await (await navigator.serviceWorker.getRegistration())?.update(); });
    await expect.poll(() => fresh.evaluate(async () => Boolean((await navigator.serviceWorker.getRegistration())?.installing)), { timeout: 30_000 }).toBe(false);
    expect((await controllerStatus(fresh)).buildId).toBe(nextBuild);
    expect((await controllerStatus(fresh)).complete).toBe(true);
    await fresh.evaluate(async ({ side, buildId, base }) => { const cache = await caches.open(`zen-read-${side}-precache-v${buildId}`); await cache.delete(`${base}index.html`); }, { side, buildId: nextBuild, base });
    expect((await controllerStatus(fresh)).complete).toBe(false);
  } finally { await context.close(); await new Promise<void>((resolve, reject) => server.close(error => error ? reject(error) : resolve())); }
});
