import http from 'node:http';
import { createHash } from 'node:crypto';
import { createFixtures } from '../epub/generate.mjs';
import { handleLibrary } from './library.mjs';

const port = 4175;
const origin = 'http://localhost:4173';
const fixtures = await createFixtures();
const digest = bytes => createHash('sha256').update(bytes).digest('hex');
// These deliberately public, fictional credentials exist only in process memory.
const authorization = `Basic ${Buffer.from('m0-fixture:fixture-only-not-a-secret').toString('base64')}`;
const fixtureOrigin = `http://localhost:${port}`;
const book = fixtures['m0.epub'];
const bookDigest = digest(book);
const readMethods = 'GET, HEAD, OPTIONS, PROPFIND';
const allowedHeaders = 'Authorization, Content-Type, Depth, Destination, X-M0-Explicit-Write';
const exposedHeaders = 'Allow, DAV, ETag, X-M0-Page, X-M0-Next, X-M0-Digest, X-M0-Version, X-M0-Fixture-Write, WWW-Authenticate, Retry-After';
const response = (res, status, body = '', headers = {}) => {
  res.writeHead(status, {
    'Access-Control-Allow-Origin': origin,
    'Access-Control-Allow-Methods': `${readMethods}, MOVE`,
    'Access-Control-Allow-Headers': allowedHeaders,
    'Access-Control-Expose-Headers': exposedHeaders,
    'Cache-Control': 'no-store', Vary: 'Origin',
    ...headers,
  });
  res.end(body);
};
const bookHeaders = {
  'Content-Type': 'application/epub+zip', ETag: `"${bookDigest}"`,
  'X-M0-Digest': bookDigest, 'X-M0-Version': '1', 'X-M0-Page': 'complete',
};
const collection = '<d:response><d:href>/dav/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>';
const entry = `<d:response><d:href>/dav/m0.epub</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontenttype>application/epub+zip</d:getcontenttype><d:getetag>"${bookDigest}"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>`;
const listing = content => `<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">${content}</d:multistatus>`;
// Test-only, loopback-bound evidence: never retain header values, bodies or arbitrary URLs.
const auditLimit = 256;
const audit = [];
let auditSequence = 0;
const auditPaths = new Set(['m0.epub', 'basic-auth', 'bad-hash', 'new-version', 'write', 'write-target', '401', '403', '429', '503', 'redirect', 'digest-only', 'partial', 'paginated', 'pagination-loop', 'pagination-truncated'].map(name => `/dav/${name}`));
const auditMethods = new Set(['GET', 'HEAD', 'OPTIONS', 'PROPFIND', 'MOVE', 'PUT', 'DELETE', 'POST', 'PATCH', 'COPY', 'MKCOL', 'LOCK', 'UNLOCK']);
const auditHeaderNames = new Set(allowedHeaders.toLowerCase().split(',').map(value => value.trim()));
const server = http.createServer(async (request, res) => {
  const url = new URL(request.url ?? '/', fixtureOrigin);
  if (await handleLibrary(request, res, url)) return;
  const method = request.method ?? '';
  if (request.headers.origin && request.headers.origin !== origin) return response(res, 403);
  if (url.pathname === '/__evidence') {
    if (method !== 'GET') return response(res, 405, '', { Allow: 'GET' });
    const rawAfter = url.searchParams.get('after');
    const after = rawAfter === null ? auditSequence : Number(rawAfter);
    if (!Number.isSafeInteger(after) || after < 0 || after > auditSequence) return response(res, 400);
    const truncated = after < (audit[0]?.seq ?? auditSequence + 1) - 1;
    return response(res, 200, JSON.stringify({ cursor: auditSequence, truncated, entries: audit.filter(item => item.seq > after) }), { 'Content-Type': 'application/json' });
  }
  if (url.pathname.startsWith('/dav/')) {
    const requestedMethod = request.headers['access-control-request-method'];
    const record = {
      pathname: auditPaths.has(url.pathname) ? url.pathname : '/dav/<other>',
      method: auditMethods.has(method) ? method : 'OTHER',
      isPreflight: method === 'OPTIONS' && requestedMethod !== undefined,
      requestedMethod: requestedMethod === undefined ? '' : auditMethods.has(requestedMethod) ? requestedMethod : 'OTHER',
      requestedHeaders: [...new Set(String(request.headers['access-control-request-headers'] ?? '').toLowerCase().split(',').map(value => value.trim()).filter(Boolean).map(value => auditHeaderNames.has(value) ? value : '<other>'))].slice(0, auditHeaderNames.size + 1),
      authorization: request.headers.authorization === undefined ? 'absent' : request.headers.authorization === authorization ? 'fixture-match' : 'other',
      cookiePresent: request.headers.cookie !== undefined,
    };
    res.once('finish', () => {
      audit.push({ seq: ++auditSequence, ...record, status: res.statusCode });
      if (audit.length > auditLimit) audit.shift();
    });
  }
  if (url.pathname === '/' && method === 'GET') return response(res, 204);
  if (!url.pathname.startsWith('/dav/')) return response(res, 404);
  const isWriteFixture = url.pathname === '/dav/write';
  const methods = isWriteFixture ? 'OPTIONS, MOVE' : readMethods;
  if (method === 'OPTIONS') {
    const requestedMethod = request.headers['access-control-request-method'];
    const requestedHeaders = String(request.headers['access-control-request-headers'] ?? '').toLowerCase().split(',').map(value => value.trim()).filter(Boolean);
    const permitted = allowedHeaders.toLowerCase().split(',').map(value => value.trim());
    if ((requestedMethod && !methods.split(', ').includes(requestedMethod)) || requestedHeaders.some(value => !permitted.includes(value))) return response(res, 403);
    return response(res, 204, '', { Allow: methods, DAV: '1', 'Access-Control-Allow-Methods': methods, 'Access-Control-Max-Age': '0' });
  }
  // Guard methods before scenario routing: no GET endpoint can accidentally accept a write.
  if (!methods.split(', ').includes(method)) return response(res, 405, '', { Allow: methods });
  if (request.headers.authorization !== authorization) return response(res, 401, 'fixture Basic credentials required', { 'WWW-Authenticate': 'Basic realm="m0-fixture", charset="UTF-8"' });
  if (isWriteFixture) {
    if (request.headers['x-m0-explicit-write'] !== 'fixture-only' || request.headers.destination !== `${fixtureOrigin}/dav/write-target`) return response(res, 403, 'explicit fixture-only MOVE authorization required');
    // An isolated protocol fixture only: no disk, user DAV, or book is modified.
    request.resume();
    return response(res, 204, '', { 'X-M0-Fixture-Write': 'verified' });
  }
  if (url.pathname === '/dav/401') return response(res, 401, 'fixture unauthorized', { 'WWW-Authenticate': 'Basic realm="m0-fixture"' });
  if (url.pathname === '/dav/403') return response(res, 403, 'fixture forbidden');
  if (url.pathname === '/dav/429' || url.pathname === '/dav/503') return response(res, Number(url.pathname.slice(-3)), 'fixture retry later', { 'Retry-After': '1' });
  if (url.pathname === '/dav/redirect') return response(res, 302, '', { Location: '/dav/m0.epub' });
  if (url.pathname === '/dav/digest-only') return response(res, 401, 'digest required', { 'WWW-Authenticate': 'Digest realm="fixture", nonce="fixed"' });
  if (url.pathname === '/dav/partial') return response(res, 206, method === 'HEAD' ? '' : book.subarray(0, 32), { ...bookHeaders, 'X-M0-Page': 'partial', 'Content-Range': `bytes 0-31/${book.length}` });
  if (['/dav/paginated', '/dav/pagination-loop', '/dav/pagination-truncated'].includes(url.pathname)) {
    if (method !== 'PROPFIND') return response(res, 405, '', { Allow: 'OPTIONS, PROPFIND' });
    if (request.headers.depth !== '1') return response(res, 400, 'fixture listing requires Depth: 1');
    const secondPage = url.searchParams.get('page') === '2';
    const headers = { 'Content-Type': 'application/xml; charset=utf-8', 'X-M0-Version': '1', 'X-M0-Page': secondPage ? 'complete' : 'partial' };
    if (!secondPage && url.pathname === '/dav/paginated') headers['X-M0-Next'] = `${url.pathname}?page=2`;
    if (url.pathname === '/dav/pagination-loop') headers['X-M0-Next'] = url.pathname;
    return response(res, 207, listing(secondPage ? entry : collection), headers);
  }
  if (['/dav/m0.epub', '/dav/basic-auth', '/dav/bad-hash', '/dav/new-version'].includes(url.pathname)) {
    if (method === 'PROPFIND') return response(res, 207, listing(entry), { 'Content-Type': 'application/xml; charset=utf-8', 'X-M0-Version': '1', 'X-M0-Page': 'complete' });
    const headers = { ...bookHeaders };
    if (url.pathname === '/dav/bad-hash') headers['X-M0-Digest'] = '0'.repeat(64);
    if (url.pathname === '/dav/new-version') headers['X-M0-Version'] = '2';
    return response(res, 200, method === 'HEAD' ? '' : book, headers);
  }
  return response(res, 404);
});
server.listen({ host: '127.0.0.1', port }, () => console.log(`M0 controlled DAV fixture http://localhost:${port}`));
process.once('SIGTERM', () => server.close());
process.once('SIGINT', () => server.close());
