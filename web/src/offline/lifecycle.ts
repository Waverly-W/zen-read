import { sideBase } from '../security/origins';

export type OfflineSide = 'app' | 'reader';
export type OfflineState = 'installing' | 'ready' | 'waiting' | 'blocked' | 'unsupported' | 'error';
export type PrecacheResource = { path: string; sha256: string };
export type PrecacheManifest = { protocol: 1; buildId: string; resources: PrecacheResource[] };
export type PreparationMessage = {
  protocol: 1;
  type: 'offline-preparation';
  side: OfflineSide;
  buildId: string;
  state: OfflineState;
  reason?: string;
};
export type SwBuild = { protocol: 1; buildId: string; appOrigin: string; readerOrigin: string };
export type ExtendableEventLike = { waitUntil(promise: Promise<unknown>): void };
export type FetchEventLike = ExtendableEventLike & { request: Request; respondWith(response: Promise<Response>): void };

type CacheLike = Pick<Cache, 'put' | 'match'> & { delete?: (request: RequestInfo) => Promise<boolean> };
type Fetcher = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;
export type SwScope = {
  addEventListener: (type: string, listener: (event: unknown) => void) => void;
  caches: CacheStorage;
  fetch: Fetcher;
  location: Location;
  clients?: { matchAll(options?: unknown): Promise<Array<{ postMessage(message: unknown): void }>> };
};

export const cacheName = (side: OfflineSide, buildId: string) => `zen-read-${side}-precache-v${buildId}`;
export const preparationMessage = (side: OfflineSide, buildId: string, state: OfflineState, reason?: string): PreparationMessage => ({
  protocol: 1, type: 'offline-preparation', side, buildId, state, ...(reason ? { reason } : {}),
});

const PARALLEL_DOWNLOADS = 4;

function validDigest(value: string): boolean { return /^[0-9a-f]{64}$/i.test(value); }
function resourceURL(path: string, origin: string): URL | null {
  if (typeof path !== 'string' || !path.startsWith('/') || path.startsWith('//') || path.includes('?') || path.includes('#') || path.includes('\\')) return null;
  try { const url = new URL(path, origin); return url.origin === origin && url.pathname === path ? url : null; } catch { return null; }
}
function precachePath(request: Request, manifest: PrecacheManifest, origin: string, base: string): string | null {
  // Reloading a page passes its fragment (#/read/…) along; it does not change which file is meant.
  const actual = new URL(request.url);
  if (actual.origin !== origin || actual.search || request.method !== 'GET') return null;
  const path = actual.pathname === base ? `${base}index.html` : actual.pathname;
  return manifest.resources.some(resource => resource.path === path) ? path : null;
}
export function isPrecacheRequest(request: Request, manifest: PrecacheManifest, origin: string, base = '/'): boolean {
  return precachePath(request, manifest, origin, base) !== null;
}

async function sha256(bytes: ArrayBuffer): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', bytes);
  return [...new Uint8Array(hash)].map(byte => byte.toString(16).padStart(2, '0')).join('');
}
function checkManifest(manifest: PrecacheManifest): void {
  if (manifest.protocol !== 1 || !/^[0-9a-f]{16}$/.test(manifest.buildId) || !Array.isArray(manifest.resources) || manifest.resources.length > 2048) throw new Error('INVALID_PRECACHE_MANIFEST');
  const seen = new Set<string>();
  for (const resource of manifest.resources) {
    if (!validDigest(resource.sha256) || seen.has(resource.path) || !resourceURL(resource.path, 'https://precache.invalid')) throw new Error('INVALID_PRECACHE_MANIFEST');
    seen.add(resource.path);
  }
}

export async function installPrecache(manifest: PrecacheManifest, cache: CacheLike, fetcher: Fetcher = fetch): Promise<void> {
  checkManifest(manifest);
  const verified: Array<[Request, Response]> = [];
  const fetchVerified = async (resource: PrecacheResource) => {
    const request = new Request(new URL(resource.path, typeof location === 'undefined' ? 'https://precache.invalid' : location.origin), { method: 'GET', credentials: 'same-origin', redirect: 'error' });
    const response = await fetcher(request);
    if (!response.ok || response.type === 'opaque' || response.redirected) throw new Error('PRECACHE_RESPONSE_INVALID');
    const bytes = await response.arrayBuffer();
    if ((await sha256(bytes)).toLowerCase() !== resource.sha256.toLowerCase()) throw new Error('PRECACHE_DIGEST_MISMATCH');
    verified.push([request, new Response(bytes, { status: response.status, statusText: response.statusText, headers: response.headers })]);
  };
  // One after another, every small file cost a full round trip. Browsers allow six connections per
  // host over HTTP/1.1, and the page being read needs some of them.
  const queue = manifest.resources.values();
  let failed = false;
  await Promise.all(Array.from({ length: PARALLEL_DOWNLOADS }, async () => {
    for (const resource of queue) {
      if (failed) return;
      try { await fetchVerified(resource); } catch (error) { failed = true; throw error; }
    }
  }));
  for (const [request, response] of verified) await cache.put(request, response);
}
export async function verifyPrecache(manifest: PrecacheManifest, cache: Pick<Cache, 'match'>): Promise<boolean> {
  try {
    checkManifest(manifest);
    for (const resource of manifest.resources) {
      const response = await cache.match(resource.path);
      if (!response || !response.ok || response.type === 'opaque' || response.redirected) return false;
      if (await sha256(await response.arrayBuffer()) !== resource.sha256.toLowerCase()) return false;
    }
    return true;
  } catch { return false; }
}

export function bindOfflineServiceWorker(scope: SwScope, side: OfflineSide, build: SwBuild, manifest: PrecacheManifest): void {
  const name = cacheName(side, build.buildId);
  scope.addEventListener('message', (rawEvent: unknown) => {
    const event = rawEvent as { data: unknown; ports: MessagePort[]; waitUntil(promise: Promise<unknown>): void };
    if (!event.data || typeof event.data !== 'object' || event.ports.length !== 1) return;
    const message = event.data as Record<string, unknown>;
    if (message.protocol !== 1 || message.type !== 'offline-status-query' || typeof message.nonce !== 'string' || message.nonce.length !== 36 || Object.keys(message).length !== 3) return;
    event.waitUntil((async () => {
      const cache = await scope.caches.open(name);
      const complete = await verifyPrecache(manifest, cache);
      event.ports[0].postMessage({ protocol: 1, type: 'offline-status', nonce: message.nonce, side, buildId: build.buildId, complete });
      event.ports[0].close();
    })());
  });
  const notify = async (message: PreparationMessage) => {
    await scope.clients?.matchAll({ type: 'window', includeUncontrolled: true }).then(clients => Promise.all(clients.map(client => client.postMessage(message))));
  };
  scope.addEventListener('install', (rawEvent: unknown) => {
    const event = rawEvent as ExtendableEventLike;
    event.waitUntil((async () => {
      const pendingName = `${name}-pending-${crypto.randomUUID()}`;
      const pending = await scope.caches.open(pendingName);
      try {
        await installPrecache(manifest, pending, scope.fetch);
        const target = await scope.caches.open(name);
        for (const resource of manifest.resources) {
          const response = await pending.match(resource.path);
          if (!response) throw new Error('PRECACHE_COMMIT_MISSING');
          await target.put(resource.path, response);
        }
        await scope.caches.delete(pendingName);
        await notify(preparationMessage(side, build.buildId, 'installing', 'PRECACHE_VERIFIED_WAITING_ACTIVATION'));
      } catch (error) {
        await scope.caches.delete(pendingName);
        await notify(preparationMessage(side, build.buildId, 'error', error instanceof Error ? error.message : 'PRECACHE_FAILED'));
        throw error;
      }
    })());
  });
  // Deliberately no skipWaiting/clients.claim/cache sweeping. Activation is browser-coordinated.
  scope.addEventListener('fetch', (rawEvent: unknown) => {
    const event = rawEvent as FetchEventLike;
    const request = event.request;
    const path = precachePath(request, manifest, scope.location.origin, sideBase(side));
    if (!path) return;
    event.respondWith((async () => {
      const cache = await scope.caches.open(name);
      const cached = await cache.match(request);
      if (cached) return cached;
      if (path !== new URL(request.url).pathname) return (await cache.match(path)) ?? scope.fetch(request);
      return scope.fetch(request);
    })());
  });
}
