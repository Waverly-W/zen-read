import path from 'node:path';
import { createServer } from 'vite';
import { WEB, requireInputs, publicConfig, buildIdentity, fail } from './common.mjs';
import { forwardPairing } from './serve.mjs';
const servers = [];
async function close() { await Promise.all(servers.map(server => server.close())); }
async function main() {
  if (process.argv.length > 2) throw Error('dev takes no arguments; uses only the fixed localhost origin pair');
  await requireInputs();
  const origins = publicConfig('development');
  process.env.WEB_INTERNAL_BUILD_ID = await buildIdentity(origins);
  for (const side of ['app', 'reader']) {
    // HMR-only relaxation is deliberately local to this script; no production
    // config or static server includes unsafe-eval / websocket permissions.
    const server = await createServer({
      configFile: path.join(WEB, `vite.${side}.ts`), mode: 'development',
      server: { headers: { 'Content-Security-Policy': `default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self' ws://localhost:4173 ws://localhost:4174 https:; frame-src ${origins.readerOrigin} blob:; img-src 'self' blob: data:; object-src 'none'; base-uri 'none'` } },
    });
    if (side === 'app') server.middlewares.use((request, response, next) => { if (request.url?.startsWith('/pair/')) forwardPairing(request, response); else next(); });
    servers.push(server);
    await server.listen();
    server.httpServer?.on('error', error => { close().finally(() => fail(error)); });
    server.printUrls();
  }
  console.log('HMR only: not evidence of static CSP, SW or offline readiness');
}
process.once('SIGINT', () => { close().catch(fail); });
process.once('SIGTERM', () => { close().catch(fail); });
main().catch(error => { close().finally(() => fail(error)); });
