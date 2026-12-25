import http from 'node:http';
import path from 'node:path';
import { readFile } from 'node:fs/promises';
import { sideBase } from '../src/security/origins.ts';
import { DIST, readManifests, regularWithin, digest, isMain, fail } from './common.mjs';

const servers = [];
// Port of the pairing relay on this machine: `python3 deploy/pair/relay.py --port 4176 --origin http://localhost:4173`.
export const PAIR_PORT = 4176;
/** What nginx does for /pair/ in production. */
export function forwardPairing(request, response) {
  const { origin, 'content-length': length } = request.headers;
  const upstream = http.request({ host: '127.0.0.1', port: PAIR_PORT, method: request.method, path: request.url, headers: { ...(origin ? { origin } : {}), ...(length ? { 'content-length': length } : {}) } }, answer => { response.writeHead(answer.statusCode ?? 502, answer.headers); answer.pipe(response); });
  upstream.on('error', () => { if (!response.headersSent) response.writeHead(502, { 'Cache-Control': 'no-store' }); response.end(); });
  request.pipe(upstream);
}
function close() { for (const server of servers) server.close(); }
export function staticCsp(side, app, reader, mode = 'production') {
  const dav = mode === 'development' ? ' http://localhost:4175' : '';
  return side === 'app'
    ? `default-src 'none'; script-src 'self'; worker-src 'self'; style-src 'self'; img-src 'self' blob: data:; font-src 'self'; frame-src ${reader}; connect-src 'self' https:${dav}; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`
    : `default-src 'none'; script-src 'self'; worker-src 'self'; connect-src 'self' blob:; img-src 'self' blob: data:; font-src 'self' blob: data:; style-src 'self' blob: 'unsafe-inline'; frame-src 'self' blob:; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors ${app}`;
}
const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8', '.map': 'application/json; charset=utf-8', '.txt': 'text/plain; charset=utf-8', '.md': 'text/plain; charset=utf-8', '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.webp': 'image/webp', '.woff2': 'font/woff2', '.wasm': 'application/wasm' };
async function main() {
  if (process.argv.length > 2) throw Error('serve takes no arguments and never builds');
  const manifests = await readManifests();
  // This is not a TLS reverse proxy or production hosting configuration.
  if (manifests[0].mode !== 'development') throw Error('Local serve requires the fixed localhost development-origin build; production HTTPS hosting is external');
  for (const [index, side] of ['app', 'reader'].entries()) {
    const manifest = manifests[index], port = 4173 + index, host = `localhost:${port}`;
    const server = http.createServer(async (request, response) => {
      const reject = status => { response.writeHead(status, { 'Cache-Control': 'no-store' }); response.end(); };
      response.setHeader('Content-Security-Policy', staticCsp(side, manifest.appOrigin, manifest.readerOrigin, manifest.mode));
      response.setHeader('X-Content-Type-Options', 'nosniff');
      response.setHeader('Referrer-Policy', 'no-referrer');
      try {
        if (request.headers.host !== host || (request.headers.origin && ![manifest.appOrigin, manifest.readerOrigin].includes(request.headers.origin))) return reject(403);
        if (side === 'app' && request.url?.startsWith('/pair/')) return forwardPairing(request, response);
        if (!['GET', 'HEAD'].includes(request.method ?? '')) return reject(405);
        const raw = request.url ?? '';
        if (!raw.startsWith('/') || raw.startsWith('//') || /[\\?#\x00-\x20\x7f]/.test(raw) || /%(?:2e|2f|5c|25|0[0-9a-f]|1[0-9a-f]|7f)/i.test(raw)) return reject(400);
        const base = sideBase(side);
        if (!raw.startsWith(base)) return reject(404);
        let relative;
        try { relative = raw === base ? 'index.html' : decodeURIComponent(raw.slice(base.length)); } catch { return reject(400); }
        if (!relative || relative.split('/').some(part => !part || part === '.' || part === '..')) return reject(400);
        if (relative !== 'build-manifest.json' && !Object.hasOwn(manifest.files, relative)) return reject(404);
        const bytes = await readFile(await regularWithin(path.join(DIST, side), relative));
        const hash = digest(bytes);
        if (relative !== 'build-manifest.json' && manifest.files[relative] !== hash) return reject(503);
        if (relative === 'build-manifest.json') {
          const current = JSON.parse(bytes.toString('utf8'));
          if (current.buildId !== manifest.buildId || current.origin !== manifest.origin) return reject(503);
        }
        const noStore = /\.html$/.test(relative) || ['build-manifest.json', 'precache-manifest.json', 'sw.js'].includes(relative);
        const hashed = path.basename(relative).includes(hash.slice(0, 16));
        response.setHeader('Cache-Control', noStore ? 'no-store' : hashed ? 'public, max-age=31536000, immutable' : 'no-cache, must-revalidate');
        response.setHeader('Content-Type', MIME[path.extname(relative)] ?? 'application/octet-stream');
        response.setHeader('Content-Length', bytes.length);
        response.writeHead(200);
        response.end(request.method === 'HEAD' ? undefined : bytes);
      } catch { reject(503); }
    });
    servers.push(server);
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen({ host: '127.0.0.1', port, exclusive: true }, resolve);
    });
    server.on('error', error => { close(); fail(error); });
  }
  console.log(`Static dual-origin build ${manifests[0].buildId}: http://localhost:4173${sideBase('app')} / http://localhost:4174/`);
}
if (isMain(import.meta)) {
  process.once('SIGINT', close);
  process.once('SIGTERM', close);
  main().catch(error => { close(); fail(error); });
}
