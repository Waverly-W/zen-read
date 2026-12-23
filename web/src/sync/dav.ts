// WebDAV from a web page. Only what M1 needs: list, read, and add one immutable file.
// - Basic credentials go to the configured root only: no cookies, no redirects, no other origin.
// - A listing is complete or an error. What cannot be read as complete never looks like "empty".
// - It never deletes. Temporary uploads left by an interruption are cleaned up by the app.
import type { NormalizedAccount } from '../security/url';
import { resolveDavPath } from '../security/url';
import { SyncFailure } from './failure';
import type { RequestPolicy } from './policy';

export type DavEntry = { name: string; directory: boolean };
export type Transport = {
  /** Direct children; null when the directory does not exist. */
  list(path: string[]): Promise<DavEntry[] | null>;
  /** The whole file; null when it does not exist. */
  read(path: string[], maxBytes: number, onProgress?: (received: number, total: number | null) => void, signal?: AbortSignal): Promise<ArrayBuffer | null>;
  /** Adds a file under a new name. Resolving does not prove what is stored: read it back. */
  add(directory: string[], name: string, bytes: Uint8Array<ArrayBuffer>): Promise<void>;
};
const BODY = '<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>';
const LISTING_BYTES = 16 * 1024 * 1024, MAX_ENTRIES = 50_000, MAX_PAGES = 1000, REQUEST_MS = 60_000, FILE_MS = 30 * 60_000;
/** Jianguoyun ends a page here; a full page without a readable Link header may not be the last. */
const KNOWN_PAGE = 750;
type Options = { account: NormalizedAccount; password: string; policy: RequestPolicy; signal: AbortSignal; fetch?: typeof fetch; parseXML?: (text: string) => Document };

export function createDavTransport(options: Options): Transport {
  const { account, policy } = options;
  const send = options.fetch ?? ((input, init) => fetch(input, init));
  const parseXML = options.parseXML ?? (text => new DOMParser().parseFromString(text, 'application/xml'));
  // Kept in this closure only; never on an object that could be stored, logged or posted.
  const authorization = `Basic ${btoa(String.fromCharCode(...new TextEncoder().encode(`${account.username}:${options.password}`)))}`;
  const locate = (path: string[]): string => {
    const resolved = resolveDavPath(account, path);
    if (!resolved.ok) throw new SyncFailure('UNSAFE_PATH');
    return resolved.value;
  };
  const label = (path: string[]): string => path.join('/');

  async function request(method: string, url: string, init: { headers?: Record<string, string>; body?: BodyInit; ms?: number; signal?: AbortSignal } = {}): Promise<Response> {
    options.signal.throwIfAborted();
    policy.beforeRequest();
    const timeout = AbortSignal.timeout(init.ms ?? REQUEST_MS);
    let response: Response;
    try {
      response = await send(url, {
        method, mode: 'cors', credentials: 'omit', redirect: 'error', cache: 'no-store', referrerPolicy: 'no-referrer',
        headers: { ...init.headers, Authorization: authorization }, body: init.body,
        signal: AbortSignal.any([options.signal, timeout, ...(init.signal ? [init.signal] : [])]),
      });
    } catch (error) { throw networkFailure(error, timeout, method); }
    await policy.observe(response.status, response.headers.get('retry-after'));
    if (response.status === 429 || response.status === 503) { void response.body?.cancel(); throw policy.failure(); }
    return response;
  }
  function networkFailure(error: unknown, timeout: AbortSignal, method: string): unknown {
    if (timeout.aborted) return new SyncFailure('TIMEOUT', method);
    if (error instanceof SyncFailure || (error instanceof DOMException && error.name === 'AbortError')) return error;
    // The browser does not say why: unreachable, certificate, redirect, or no permission for this page.
    return new SyncFailure('UNREACHABLE', method);
  }
  function refuse(response: Response, what: string): never {
    void response.body?.cancel();
    if (response.status === 401) {
      const challenge = response.headers.get('www-authenticate') ?? '';
      throw new SyncFailure(/(?:^|,)\s*Digest\s/i.test(challenge) && !/(?:^|,)\s*Basic\b/i.test(challenge) ? 'DIGEST_ONLY' : 'UNAUTHORIZED');
    }
    if (response.status === 403) throw new SyncFailure('FORBIDDEN', what);
    throw new SyncFailure('HTTP_ERROR', `${what}: HTTP ${response.status}`);
  }
  async function bytes(response: Response, maxBytes: number, what: string, onProgress?: (received: number, total: number | null) => void): Promise<ArrayBuffer> {
    const declared = Number(response.headers.get('content-length') ?? NaN), total = Number.isSafeInteger(declared) ? declared : null;
    if (total !== null && total > maxBytes) { void response.body?.cancel(); throw new SyncFailure('TOO_LARGE', what); }
    const chunks: Uint8Array<ArrayBuffer>[] = [];
    let size = 0;
    const reader = response.body?.getReader();
    try {
      for (;;) {
        const part = await reader?.read();
        if (!part || part.done) break;
        size += part.value.byteLength;
        if (size > maxBytes) { void reader!.cancel(); throw new SyncFailure('TOO_LARGE', what); }
        chunks.push(part.value as Uint8Array<ArrayBuffer>);
        onProgress?.(size, total);
      }
    } catch (error) {
      if (error instanceof SyncFailure || (error instanceof DOMException && error.name === 'AbortError')) throw error;
      throw new SyncFailure('INTERRUPTED', what);
    }
    const result = new Uint8Array(size);
    let offset = 0;
    for (const chunk of chunks) { result.set(chunk, offset); offset += chunk.byteLength; }
    return result.buffer;
  }

  return {
    async list(path) {
      const base = `${locate(path)}/`, what = label(path);
      const entries = new Map<string, DavEntry>(), visited = new Set<string>();
      let target = base;
      for (;;) {
        if (visited.has(target) || visited.size >= MAX_PAGES) throw new SyncFailure('LISTING_INCOMPLETE', what);
        visited.add(target);
        const response = await request('PROPFIND', target, { headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' }, body: BODY });
        if (response.status === 404 && visited.size === 1) { void response.body?.cancel(); return null; }
        if (response.status !== 207) refuse(response, what);
        const page = parseListing(parseXML, new TextDecoder().decode(await bytes(response, LISTING_BYTES, what)), target, base, what);
        for (const entry of page) entries.set(entry.name, entry);
        if (entries.size > MAX_ENTRIES) throw new SyncFailure('TOO_LARGE', what);
        const next = nextLink(response.headers.get('link'));
        if (!next) {
          if (page.length > 0 && page.length % KNOWN_PAGE === 0) throw new SyncFailure('LISTING_INCOMPLETE', what);
          return [...entries.values()];
        }
        let resolved: URL;
        try { resolved = new URL(next, target); } catch { throw new SyncFailure('LISTING_INCOMPLETE', what); }
        const origin = new URL(base);
        if (resolved.origin !== origin.origin || resolved.username || resolved.pathname.replace(/\/+$/, '') !== origin.pathname.replace(/\/+$/, '')) throw new SyncFailure('LISTING_INCOMPLETE', what);
        target = resolved.href;
      }
    },
    async read(path, maxBytes, onProgress, signal) {
      const response = await request('GET', locate(path), { ms: onProgress ? FILE_MS : REQUEST_MS, signal });
      if (response.status === 404) { void response.body?.cancel(); return null; }
      if (response.status !== 200) refuse(response, label(path));
      return bytes(response, maxBytes, label(path), onProgress);
    },
    async add(directory, name, content) {
      const put = async (target: string[]): Promise<void> => {
        const response = await request('PUT', locate(target), { headers: { 'Content-Type': 'application/json' }, body: content });
        if (![200, 201, 204].includes(response.status)) refuse(response, 'PUT');
        void response.body?.cancel();
      };
      const final = [...directory, name];
      if (policy.state.moveSupported === false) { await put(final); return; }
      const temporary = [...directory, `.zenread-${crypto.randomUUID()}.part`];
      await put(temporary);
      const response = await request('MOVE', locate(temporary), { headers: { Destination: locate(final), Overwrite: 'T' } });
      if ([200, 201, 204].includes(response.status)) { void response.body?.cancel(); await policy.setMoveSupported(true); return; }
      // Browsers resend a request whose connection broke. If the first MOVE had already worked,
      // the second finds nothing to move. The caller reads the file back, which settles it.
      if (response.status === 404) { void response.body?.cancel(); return; }
      // Only a clear "no such method" changes the way of writing. Anything else is a failed attempt.
      if (response.status !== 405 && response.status !== 501) refuse(response, 'MOVE');
      void response.body?.cancel();
      await policy.setMoveSupported(false);
      await put(final);
    },
  };
}

function nextLink(header: string | null): string | null {
  return header ? /<([^>]+)>\s*;[^,]*\brel\s*=\s*"?next"?/i.exec(header)?.[1] ?? null : null;
}
const segmentsOf = (pathname: string): string[] => pathname.split('/').filter(Boolean).map(part => { try { return decodeURIComponent(part); } catch { return part; } });
function parseListing(parseXML: (text: string) => Document, text: string, target: string, base: string, what: string): DavEntry[] {
  const invalid = (): SyncFailure => new SyncFailure('INVALID_LISTING', what);
  if (/<!doctype|<!entity/i.test(text)) throw invalid();
  const document = parseXML(text), DAV = 'DAV:';
  if (document.getElementsByTagName('parsererror').length || document.documentElement?.localName !== 'multistatus' || document.documentElement.namespaceURI !== DAV) throw invalid();
  const responses = [...document.getElementsByTagNameNS(DAV, 'response')];
  if (!responses.length) throw invalid();
  const parent = segmentsOf(new URL(base).pathname), entries: DavEntry[] = [];
  for (const response of responses) {
    const children = (name: string): Element[] => [...response.children].filter(child => child.namespaceURI === DAV && child.localName === name);
    const href = children('href')[0]?.textContent?.trim();
    if (!href) throw invalid();
    let path: string[];
    // Compared decoded and without the host: servers behind a proxy may name their inner one.
    try { path = segmentsOf(new URL(href, target).pathname); } catch { throw invalid(); }
    if (path.length !== parent.length + 1 || !parent.every((part, index) => path[index] === part)) continue;
    const status = children('status')[0]?.textContent?.trim();
    if (status && !/\s2\d\d(?:\s|$)/.test(status)) throw new SyncFailure('LISTING_INCOMPLETE', what);
    const name = path.at(-1)!;
    if (/[\\/]/.test(name) || name === '.' || name === '..') throw invalid();
    const found = children('propstat').filter(item => /\s200(?:\s|$)/.test([...item.children].find(child => child.localName === 'status')?.textContent?.trim() ?? ''));
    entries.push({ name, directory: found.some(item => item.getElementsByTagNameNS(DAV, 'collection').length > 0) });
  }
  return entries;
}
