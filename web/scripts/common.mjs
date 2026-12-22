import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { readFile, readdir, lstat, realpath } from 'node:fs/promises';
import { parsePublicOrigins } from '../src/security/origins.ts';
export const WEB = fileURLToPath(new URL('../', import.meta.url));
export const REPO = path.resolve(WEB, '..');
export const DIST = path.join(WEB, 'dist');
export const ENGINE = path.join(REPO, 'reader/engine/src/main/assets/reader');
export const digest = bytes => createHash('sha256').update(bytes).digest('hex');
export const slash = value => value.split(path.sep).join('/');
export const json = async file => JSON.parse(await readFile(file, 'utf8'));
// Mixed project NOTICE is attribution, not a single-SPDX license. Keep the
// original text (including OpenCC provenance) alongside the reader's Anx MIT.
export const projectSources = [
  ['LICENSE', 'licenses/project/GPL-3.0.txt', 'GPL-3.0-or-later'],
  ['packages/sync-core/LICENSE', 'licenses/sync-core/LICENSE', 'GPL-3.0-or-later'],
  ['feature/settings/src/main/assets/licenses/foliate-js-MIT.txt', 'licenses/engine/foliate-js-MIT.txt', 'MIT'],
  ['feature/settings/src/main/assets/licenses/Apache-2.0.txt', 'licenses/engine/Apache-2.0.txt', 'Apache-2.0'],
  ['reader/engine/src/main/assets/reader/UPSTREAM.md', 'licenses/engine/UPSTREAM.txt', 'MIT'],
  ['LICENSES/Anx-Reader-MIT.txt', 'licenses/engine/Anx-Reader-MIT.txt', 'MIT', 'reader-engine-copyright-and-license'],
  ['NOTICE', 'licenses/project/NOTICE.txt', null, 'project-and-upstream-attribution'],
];
export async function legalFiles(root) {
  const found = [];
  async function walk(dir, prefix = '', depth = 0) {
    for (const entry of await readdir(dir, { withFileTypes: true })) {
      if (entry.name === 'node_modules' || entry.name.startsWith('.')) continue;
      const relative = prefix + entry.name;
      if (entry.isDirectory() && depth < 4) await walk(path.join(dir, entry.name), relative + '/', depth + 1);
      else if (entry.isFile() && /^(?:(?:licen[cs]e|copying|notice|copyright)(?:[.\-_]|$)|third[-_]?party[-_]?notices?(?:[-_]?text)?(?:[.\-_]|$))/i.test(entry.name)) found.push(relative);
    }
  }
  await walk(root);
  return found.sort();
}
export async function engineNoticeFiles(root = ENGINE) {
  return (await files(root)).filter(relative => relative.startsWith('src/vendor/') || /\.LICENSE\.txt$/.test(relative) || relative.startsWith('opencc/'));
}
export function publicConfig(mode = 'production') {
  const parsed = parsePublicOrigins({ mode, appOrigin: process.env.WEB_APP_ORIGIN, readerOrigin: process.env.WEB_READER_ORIGIN });
  if (!parsed.ok) throw Error(parsed.code);
  return parsed.value;
}
export function commandMode(args = process.argv.slice(2)) {
  if (args.length === 0) return 'production';
  if (args.length === 2 && args[0] === '--mode' && ['development', 'production'].includes(args[1])) return args[1];
  throw Error('Only --mode development|production is supported');
}
export async function files(root) {
  const output = [];
  async function walk(dir) {
    for (const entry of await readdir(dir, { withFileTypes: true })) {
      const file = path.join(dir, entry.name);
      const stat = await lstat(file);
      if (stat.isSymbolicLink()) throw Error(`Symlink forbidden: ${file}`);
      if (stat.isDirectory()) await walk(file);
      else if (stat.isFile()) output.push(slash(path.relative(root, file)));
      else throw Error(`Non-regular resource: ${file}`);
    }
  }
  await walk(root);
  return output.sort();
}
export async function regularWithin(root, relative) {
  if (!relative || relative.includes('\\') || relative.startsWith('/') || relative.split('/').some(part => !part || part === '.' || part === '..')) throw Error('Invalid relative path');
  let current = root;
  for (const part of relative.split('/')) {
    current = path.join(current, part);
    if ((await lstat(current)).isSymbolicLink()) throw Error(`Symlink forbidden: ${relative}`);
  }
  const resolved = await realpath(current);
  if (!resolved.startsWith((await realpath(root)) + path.sep) || !(await lstat(current)).isFile()) throw Error(`Not a regular contained file: ${relative}`);
  return current;
}
export async function engineFiles(root = ENGINE) {
  const selected = (await files(root)).filter(file => file.startsWith('src/') || file.startsWith('opencc/') || /^dist\/pdf[^/]*\.js[^/]*$/.test(file) || file === 'UPSTREAM.md');
  for (const required of ['src/book.js', 'UPSTREAM.md']) if (!selected.includes(required)) throw Error(`Missing engine input: ${required}`);
  return selected;
}
export async function requireInputs(browser = false) {
  const required = [
    'web/app/index.html', 'web/reader-host/index.html', 'web/reader-host/adapter.ts',
    'web/app/sw.ts', 'web/reader-host/sw.ts', 'packages/sync-core/package.json', 'packages/sync-core/LICENSE',
    ...['index', 'record', 'merge', 'layout', 'errors'].map(name => `packages/sync-core/src/${name}.js`),
  ];
  if (browser) required.push('web/test/browser/m0.spec.ts', 'web/test/fixtures/dav/server.mjs');
  const missing = [];
  for (const relative of required) {
    try { await regularWithin(REPO, relative); } catch { missing.push(relative); }
  }
  if (missing.length) throw Error(`Required T02/T03/T04 inputs missing or unsafe:\n${missing.join('\n')}`);
}
export async function buildIdentity(origins, { web = WEB, repo = REPO, engine = path.join(repo, 'reader/engine/src/main/assets/reader') } = {}) {
  const inputs = [];
  for (const dir of ['src', 'app', 'reader-host', 'scripts']) {
    for (const relative of await files(path.join(web, dir))) {
      if (relative.split('/').some(part => part.startsWith('.') || ['node_modules', 'dist', 'coverage', 'test-results', 'playwright-report'].includes(part)) || /\.(?:pem|key|p12|pfx)$/i.test(relative)) continue;
      inputs.push([`web/${dir}/${relative}`, path.join(web, dir, relative)]);
    }
  }
  for (const file of await readdir(web)) if (/^(?:package(?:-lock)?\.json|tsconfig(?:\.node)?\.json|vite.*\.ts|vitest\.config\.ts|playwright\.config\.ts)$/.test(file)) inputs.push([`web/${file}`, await regularWithin(web, file)]);
  for (const file of await files(path.join(repo, 'packages/sync-core'))) {
    if (file === 'package.json' || file === 'LICENSE' || file.startsWith('src/')) inputs.push([`packages/sync-core/${file}`, path.join(repo, 'packages/sync-core', file)]);
  }
  for (const file of new Set([...await engineFiles(engine), ...await engineNoticeFiles(engine)])) inputs.push([`reader/engine/${file}`, await regularWithin(engine, file)]);
  for (const [relative] of projectSources) inputs.push([relative, await regularWithin(repo, relative)]);
  // Installed npm license/notice bytes are distributed too, not just package-lock.
  const lock = await json(path.join(web, 'package-lock.json'));
  for (const [relative, entry] of Object.entries(lock.packages)) {
    if (!relative) continue;
    if (!relative.startsWith('node_modules/') || relative.includes('\\') || relative.split('/').some(part => !part || part === '.' || part === '..') || entry.link) throw Error(`Unresolved lock license/source: ${relative}`);
    const dir = path.join(web, relative);
    try { if (!(await lstat(dir)).isDirectory()) throw Error('Not a package directory'); } catch (error) { if (error.code === 'ENOENT' && entry.optional) continue; throw error; }
    for (const legal of await legalFiles(dir)) inputs.push([`web/${relative}/${legal}`, await regularWithin(dir, legal)]);
  }
  const rows = [];
  for (const [name, file] of inputs.sort(([a], [b]) => a.localeCompare(b, 'en'))) rows.push([name, digest(await readFile(file))]);
  return digest(JSON.stringify({ protocol: 1, origins, inputs: rows })).slice(0, 16);
}
export async function resourceMap(root, excluded = new Set(['build-manifest.json'])) {
  const map = {};
  for (const relative of await files(root)) if (!excluded.has(relative)) map[relative] = digest(await readFile(await regularWithin(root, relative)));
  return map;
}
export async function readManifests(root = DIST) {
  const manifests = [];
  for (const name of ['app', 'reader']) {
    const manifest = await json(await regularWithin(root, `${name}/build-manifest.json`));
    if (manifest.protocol !== 1 || !/^[0-9a-f]{16}$/.test(manifest.buildId) || manifest.side !== name || !['development', 'production'].includes(manifest.mode)) throw Error('Invalid build manifest');
    const origins = publicConfig(manifest.mode);
    if (manifest.origin !== origins[name === 'app' ? 'appOrigin' : 'readerOrigin'] || manifest.appOrigin !== origins.appOrigin || manifest.readerOrigin !== origins.readerOrigin) throw Error('Manifest origin mismatch');
    if (!manifest.files || Object.hasOwn(manifest.files, 'build-manifest.json')) throw Error('Invalid resource manifest');
    const actual = await resourceMap(path.join(root, name));
    if (JSON.stringify(actual) !== JSON.stringify(manifest.files)) throw Error(`Resource inventory/digest mismatch: ${name}`);
    for (const required of ['index.html', 'sw.js', 'precache-manifest.json', 'licenses/inventory.json', 'module-graph.json']) if (!manifest.files[required]) throw Error(`Missing resource: ${required}`);
    manifests.push(manifest);
  }
  if (manifests[0].buildId !== manifests[1].buildId || manifests[0].mode !== manifests[1].mode) throw Error('VERSION_MISMATCH');
  return manifests;
}
export function isMain(meta) { return Boolean(process.argv[1]) && fileURLToPath(meta.url) === path.resolve(process.argv[1]); }
export function fail(error) { console.error(error instanceof Error ? error.message : 'Operation failed'); process.exitCode = 1; }
