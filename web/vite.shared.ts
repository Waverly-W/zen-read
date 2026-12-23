import path from 'node:path';
import { fileURLToPath } from 'node:url';
import type { UserConfig } from 'vite';
import { parsePublicOrigins, sideBase } from './src/security/origins';
const web = fileURLToPath(new URL('.', import.meta.url));
const sync = path.resolve(web, '../packages/sync-core/src');
export const syncAliases = [
  { find: /^@zen-read\/sync-core$/, replacement: path.join(sync, 'index.js') },
  ...['record', 'merge', 'layout', 'errors'].map(name => ({ find: new RegExp(`^@zen-read/sync-core/${name}$`), replacement: path.join(sync, `${name}.js`) })),
];
export function sharedConfig(side: 'app' | 'reader', mode: string): UserConfig {
  const parsed = parsePublicOrigins({ mode, appOrigin: process.env.WEB_APP_ORIGIN, readerOrigin: process.env.WEB_READER_ORIGIN });
  if (!parsed.ok) throw Error(parsed.code);
  const buildId = process.env.WEB_INTERNAL_BUILD_ID;
  if (!buildId || !/^[0-9a-f]{16}$/.test(buildId)) throw Error('Use scripts/build.mjs or scripts/dev.mjs to supply a unified content buildId');
  const origins = parsed.value;
  return {
    root: path.join(web, side === 'app' ? 'app' : 'reader-host'), base: sideBase(side), envDir: false, envPrefix: [],
    publicDir: false,
    resolve: { alias: syncAliases },
    define: { __WEB_BUILD__: JSON.stringify({ protocol: 1, buildId, ...origins }) },
    build: { target: 'es2022', outDir: path.join(web, 'dist', side), emptyOutDir: true, manifest: true },
    server: { host: '127.0.0.1', port: side === 'app' ? 4173 : 4174, strictPort: true, allowedHosts: ['localhost'], fs: { allow: [web, sync] } },
  };
}
