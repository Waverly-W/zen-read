export type DavFixtureScenario = 'm0.epub' | '401' | '403' | 'digest-only' | '429' | '503' | 'redirect' | 'partial' | 'bad-hash' | 'new-version' | 'basic-auth' | 'paginated' | 'pagination-loop' | 'pagination-truncated' | 'write';
export type DavProbeOptions = {
  credentials?: { username: string; password: string };
  explicitFixtureWrite?: boolean;
};
export type DavProbeResult =
  | { state: 'complete'; reason: string; pages: number; bytes: ArrayBuffer }
  | { state: 'blocked'; reason: string; pages: number };

const fixtureOrigin = 'http://localhost:4175';
const scenarios: readonly string[] = ['m0.epub', '401', '403', 'digest-only', '429', '503', 'redirect', 'partial', 'bad-hash', 'new-version', 'basic-auth', 'paginated', 'pagination-loop', 'pagination-truncated', 'write'];
const listingScenarios: readonly string[] = ['paginated', 'pagination-loop', 'pagination-truncated'];
const davNamespace = 'DAV:';

class DavProbeFailure extends Error {}

function fixtureUrl(value: string, base = `${fixtureOrigin}/dav/`): URL {
  const url = new URL(value, base);
  if (url.origin !== fixtureOrigin || url.username || url.password || url.hash || !url.pathname.startsWith('/dav/') || /%2f|%5c/i.test(url.pathname)) {
    throw new DavProbeFailure('UNSAFE_FIXTURE_URL');
  }
  return url;
}

// Classify actual HTTP/challenge data, never the fixture scenario's name.
function requireSuccessfulResponse(response: Response): void {
  if (response.status === 401) {
    const challenge = response.headers.get('www-authenticate') ?? '';
    const digestOnly = /(?:^|,)\s*Digest\s/i.test(challenge) && !/(?:^|,)\s*Basic\s/i.test(challenge);
    throw new DavProbeFailure(digestOnly ? 'DIGEST_ONLY_UNSUPPORTED' : 'UNAUTHORIZED');
  }
  if (response.status === 403) throw new DavProbeFailure('FORBIDDEN');
  if (response.status === 429 || response.status === 503) throw new DavProbeFailure('RETRY_LATER');
  if (response.status === 206) throw new DavProbeFailure('PARTIAL_NOT_COMPLETE');
  if (!response.ok) throw new DavProbeFailure(`HTTP_${response.status}`);
}

function requireVersion(response: Response): void {
  const version = response.headers.get('x-m0-version');
  if (version === null) throw new DavProbeFailure('MISSING_INTEGRITY_METADATA');
  if (version !== '1') throw new DavProbeFailure('UNSUPPORTED_VERSION');
}

/** Controlled localhost fixture only; no endpoint, token, or arbitrary DAV URL option. */
export async function probeDavFixture(scenario: DavFixtureScenario, signal?: AbortSignal, options: DavProbeOptions = {}): Promise<DavProbeResult> {
  let pages = 0;
  if (!scenarios.includes(scenario)) return { state: 'blocked', reason: 'INVALID_FIXTURE_SCENARIO', pages };
  if (scenario === 'write' && options.explicitFixtureWrite !== true) return { state: 'blocked', reason: 'EXPLICIT_FIXTURE_WRITE_REQUIRED', pages };
  try {
    if (signal?.aborted) return { state: 'blocked', reason: 'ABORTED', pages };
    // Deliberately fictional fixture credentials: local variables only, never storage or output.
    const credentials = options.credentials ?? { username: 'm0-fixture', password: 'fixture-only-not-a-secret' };
    if (!credentials.username || credentials.username.includes(':') || /[^\x20-\x7e]/.test(`${credentials.username}${credentials.password}`)) {
      return { state: 'blocked', reason: 'INVALID_FIXTURE_CREDENTIALS', pages };
    }
    const authorization = `Basic ${btoa(`${credentials.username}:${credentials.password}`)}`;
    const initialUrl = fixtureUrl(`/dav/${scenario}`);
    const request = async (url: URL, method: 'OPTIONS' | 'GET' | 'PROPFIND' | 'MOVE', extraHeaders: Record<string, string> = {}): Promise<Response> => {
      signal?.throwIfAborted();
      fixtureUrl(url.href);
      // Even an injected listing href cannot turn a read into a fixture write.
      if (method !== 'OPTIONS' && method !== 'MOVE' && ['/dav/write', '/dav/write-target'].includes(url.pathname)) throw new DavProbeFailure('UNSAFE_FIXTURE_URL');
      if (method === 'MOVE' && (options.explicitFixtureWrite !== true || url.href !== `${fixtureOrigin}/dav/write`)) throw new DavProbeFailure('EXPLICIT_FIXTURE_WRITE_REQUIRED');
      return fetch(url.href, {
        method, mode: 'cors', credentials: 'omit', redirect: 'error', cache: 'no-store', signal,
        headers: method === 'OPTIONS' ? {} : { Authorization: authorization, ...extraHeaders },
      });
    };

    const capability = await request(initialUrl, 'OPTIONS');
    signal?.throwIfAborted();
    requireSuccessfulResponse(capability);
    const methods = (capability.headers.get('allow') ?? '').toUpperCase().split(',').map(value => value.trim());
    const method = scenario === 'write' ? 'MOVE' : listingScenarios.includes(scenario) ? 'PROPFIND' : 'GET';
    if (!capability.headers.get('dav')?.split(',').some(value => value.trim() === '1') || !methods.includes(method)) throw new DavProbeFailure('DAV_CAPABILITY_MISSING');

    if (method === 'MOVE') {
      const moved = await request(initialUrl, 'MOVE', { 'X-M0-Explicit-Write': 'fixture-only', Destination: `${fixtureOrigin}/dav/write-target` });
      requireSuccessfulResponse(moved);
      if (moved.status !== 204 || moved.headers.get('x-m0-fixture-write') !== 'verified') throw new DavProbeFailure('FIXTURE_MOVE_UNVERIFIED');
      return { state: 'complete', reason: 'FIXTURE_MOVE_VERIFIED', pages, bytes: new ArrayBuffer(0) };
    }

    let bookUrl = initialUrl;
    if (method === 'PROPFIND') {
      const seen = new Set<string>();
      const books = new Set<string>();
      let next = initialUrl;
      while (true) {
        if (seen.has(next.href)) throw new DavProbeFailure('PAGINATION_LOOP');
        if (seen.size >= 32) throw new DavProbeFailure('PAGINATION_LIMIT');
        seen.add(next.href);
        const response = await request(next, 'PROPFIND', { Depth: '1' });
        requireSuccessfulResponse(response);
        if (response.status !== 207) throw new DavProbeFailure('INVALID_DAV_LISTING');
        requireVersion(response);
        const text = await response.text();
        if (text.length > 1_048_576 || /<!DOCTYPE|<!ENTITY/i.test(text)) throw new DavProbeFailure('INVALID_DAV_LISTING');
        const document = new DOMParser().parseFromString(text, 'application/xml');
        if (document.getElementsByTagName('parsererror').length || document.documentElement.namespaceURI !== davNamespace || document.documentElement.localName !== 'multistatus') throw new DavProbeFailure('INVALID_DAV_LISTING');
        const entries = [...document.getElementsByTagNameNS(davNamespace, 'response')];
        if (entries.length === 0) throw new DavProbeFailure('INVALID_DAV_LISTING');
        for (const entry of entries) {
          const statuses = [...entry.getElementsByTagNameNS(davNamespace, 'status')];
          if (statuses.length === 0 || statuses.some(status => !/^HTTP\/\d(?:\.\d)?\s+2\d\d(?:\s|$)/i.test(status.textContent?.trim() ?? ''))) throw new DavProbeFailure('DAV_ENTRY_FAILED');
          const hrefs = entry.getElementsByTagNameNS(davNamespace, 'href');
          if (hrefs.length !== 1 || !hrefs[0].textContent?.trim()) throw new DavProbeFailure('INVALID_DAV_LISTING');
          const href = fixtureUrl(hrefs[0].textContent.trim(), next.href);
          if (entry.getElementsByTagNameNS(davNamespace, 'collection').length === 0) {
            if (!href.pathname.endsWith('.epub')) throw new DavProbeFailure('INVALID_DAV_LISTING');
            books.add(href.href);
          }
        }
        pages += 1;
        const marker = response.headers.get('x-m0-page');
        const nextHeader = response.headers.get('x-m0-next');
        if (marker === 'complete') {
          if (nextHeader) throw new DavProbeFailure('INCOMPLETE_PAGINATION');
          break;
        }
        if (marker !== 'partial' || !nextHeader) throw new DavProbeFailure('INCOMPLETE_PAGINATION');
        next = fixtureUrl(nextHeader, next.href);
      }
      if (books.size !== 1) throw new DavProbeFailure('DAV_BOOK_COUNT_MISMATCH');
      bookUrl = fixtureUrl([...books][0]);
    }

    const response = await request(bookUrl, 'GET');
    requireSuccessfulResponse(response);
    if (response.status !== 200) throw new DavProbeFailure('UNEXPECTED_RESOURCE_STATUS');
    requireVersion(response);
    const expected = response.headers.get('x-m0-digest');
    if (!expected) throw new DavProbeFailure('MISSING_INTEGRITY_METADATA');
    if (!/^[a-f\d]{64}$/i.test(expected)) throw new DavProbeFailure('DIGEST_MISMATCH');
    const bytes = await response.arrayBuffer();
    const hash = await crypto.subtle.digest('SHA-256', bytes);
    const actual = [...new Uint8Array(hash)].map(value => value.toString(16).padStart(2, '0')).join('');
    if (actual !== expected.toLowerCase()) throw new DavProbeFailure('DIGEST_MISMATCH');
    if (response.headers.get('x-m0-page') !== 'complete' || response.headers.get('x-m0-next')) throw new DavProbeFailure('INCOMPLETE_PAGINATION');
    if (signal?.aborted) return { state: 'blocked', reason: 'ABORTED', pages };
    return { state: 'complete', reason: 'VERIFIED', pages: pages || 1, bytes };
  } catch (error) {
    return { state: 'blocked', reason: signal?.aborted ? 'ABORTED' : error instanceof DavProbeFailure ? error.message : 'NETWORK_OR_REDIRECT_ERROR', pages };
  }
}
