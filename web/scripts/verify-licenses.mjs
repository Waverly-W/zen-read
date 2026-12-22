import path from 'node:path';
import { readdir, readFile, lstat, mkdir, copyFile, writeFile } from 'node:fs/promises';
import { WEB, REPO, DIST, json, regularWithin, readManifests, digest, isMain, fail, projectSources, legalFiles, engineNoticeFiles } from './common.mjs';
import { verifyBuildGraph } from './build-graph.mjs';
// Exact SPDX IDs actually accepted for this dependency closure. Unknown expressions
// require review, not a guessed permissive license or a network lookup during build.
const SPDX = new Set(['MIT', 'Apache-2.0', 'ISC', 'BSD-2-Clause', 'BSD-3-Clause', 'CC-BY-4.0', 'CC0-1.0', 'GPL-3.0-or-later']);
/**
 * @param {{ web?: string, repo?: string, engine?: string, distribution?: { buildId: string, packages: string[] } }} [options]
 */
export async function collectLicenses({ web = WEB, repo = REPO, engine = path.join(repo, 'reader/engine/src/main/assets/reader'), distribution } = {}) {
  const lock = await json(path.join(web, 'package-lock.json'));
  if (lock.lockfileVersion !== 3 || !lock.packages || !lock.packages['']) throw Error('Missing/unsupported independent lock');
  const packageJSON = await json(path.join(web, 'package.json'));
  for (const key of ['dependencies', 'devDependencies']) {
    const expected = Object.entries(packageJSON[key] ?? {}).sort(([a], [b]) => a.localeCompare(b, 'en'));
    const actual = Object.entries(lock.packages[''][key] ?? {}).sort(([a], [b]) => a.localeCompare(b, 'en'));
    if (JSON.stringify(expected) !== JSON.stringify(actual)) throw Error('package.json and lock dependencies differ');
  }
  // No graph means the legacy complete-inventory gate (kept for regressions).
  // Production builds always pass a real, four-build Rollup distribution graph.
  if (distribution && (!Array.isArray(distribution.packages) || !/^[0-9a-f]{16}$/.test(distribution.buildId))) throw Error('Invalid license distribution scope');
  const shipped = distribution ? new Set(distribution.packages) : null;
  const packages = [], toolchainUnresolved = [];
  /** @type {{ source: string, output: string }[]} */
  const copies = [];
  const locked = new Set(Object.keys(lock.packages));
  // Enumerate installed packages too, so extra/unlocked packages cannot disappear
  // from the notice inventory merely because they have no lock entry.
  async function installed(dir, prefix = 'node_modules') {
    for (const entry of await readdir(dir, { withFileTypes: true })) {
      if (entry.name.startsWith('.')) continue;
      if (entry.isSymbolicLink()) throw Error('Linked dependencies are not allowed');
      if (!entry.isDirectory()) throw Error('Unexpected node_modules entry');
      if (entry.name.startsWith('@')) {
        for (const child of await readdir(path.join(dir, entry.name))) await inspect(path.join(dir, entry.name, child), `${prefix}/${entry.name}/${child}`);
      } else await inspect(path.join(dir, entry.name), `${prefix}/${entry.name}`);
    }
  }
  async function inspect(dir, relative) {
    if (!locked.has(relative)) throw Error(`Untracked installed dependency: ${relative}`);
    let nested = false;
    try { nested = (await lstat(path.join(dir, 'node_modules'))).isDirectory(); } catch (error) { if (error.code !== 'ENOENT') throw error; }
    if (nested) await installed(path.join(dir, 'node_modules'), `${relative}/node_modules`);
  }
  await installed(path.join(web, 'node_modules'));
  for (const [relative, entry] of Object.entries(lock.packages).sort(([a], [b]) => a.localeCompare(b, 'en'))) {
    if (!relative) continue;
    if (!relative.startsWith('node_modules/') || relative.includes('\\') || relative.split('/').some(part => !part || part === '.' || part === '..') || !SPDX.has(entry.license) || !entry.version || !entry.integrity || entry.link) throw Error(`Unresolved lock license/source: ${relative}`);
    const dir = path.join(web, relative);
    let present = true;
    try { if (!(await lstat(dir)).isDirectory()) throw Error('Not a package directory'); }
    catch (error) { if (error.code === 'ENOENT' && entry.optional) present = false; else throw error; }
    if (!present) {
      // Platform optional packages stay explicit in the lock inventory; they are
      // not installed/shipped. A missing non-optional package always fails.
      if (shipped?.has(relative)) throw Error(`Distributed package is not installed: ${relative}`);
      packages.push({ path: relative, version: entry.version, spdx: entry.license, installed: false, optional: true, texts: [], ...(shipped ? { distributed: false } : {}) });
      continue;
    }
    const pkg = await json(await regularWithin(dir, 'package.json'));
    if (pkg.version !== entry.version || pkg.license !== entry.license) throw Error(`Installed package differs from lock: ${relative}`);
    const distributed = !shipped || shipped.has(relative);
    const mayDefer = shipped && !distributed && entry.dev === true;
    const unresolved = (reason, legal) => {
      if (!mayDefer) throw Error(`${reason}: ${relative}${legal ? `/${legal}` : ''}`);
      toolchainUnresolved.push({ path: relative, version: entry.version, reason, ...(legal ? { file: legal } : {}), scope: 'not-distributed-toolchain' });
    };
    const texts = [];
    for (const legal of await legalFiles(dir)) {
      const source = await regularWithin(dir, legal);
      const bytes = await readFile(source);
      if (!bytes.length) { unresolved('Empty license text', legal); continue; }
      const output = `licenses/npm/${relative.slice('node_modules/'.length)}/${legal}`;
      texts.push({ path: output, sha256: digest(bytes) });
      if (distributed) copies.push({ source, output });
    }
    if (!texts.some(item => /(?:licen[cs]e|copying)/i.test(path.basename(item.path)))) {
      if (relative !== 'node_modules/@esbuild/linux-x64') unresolved('Missing license text');
      else {
        const parentRelative = 'node_modules/esbuild';
        const parentDir = path.join(web, parentRelative);
        const parent = await json(await regularWithin(parentDir, 'package.json'));
        const sameRepository = JSON.stringify(pkg.repository) === JSON.stringify(parent.repository);
        if (pkg.version !== parent.version || pkg.license !== parent.license || !sameRepository || parent.optionalDependencies?.[pkg.name] !== pkg.version) {
          throw Error(`Platform package does not match esbuild parent: ${relative}`);
        }
        const source = await regularWithin(parentDir, 'LICENSE.md');
        const bytes = await readFile(source);
        if (!bytes.length) throw Error(`Empty license text: ${parentRelative}/LICENSE.md`);
        const output = `licenses/npm/${relative.slice('node_modules/'.length)}/LICENSE.md`;
        texts.push({ path: output, sha256: digest(bytes), licenseSource: `${parentRelative}/LICENSE.md` });
        if (distributed) copies.push({ source, output });
      }
    }
    packages.push({ path: relative, version: entry.version, spdx: entry.license, installed: true, texts, ...(shipped ? { dev: entry.dev === true, distributed } : {}) });
  }
  const notices = [];
  for (const [relative, output, spdx, role] of projectSources) {
    if (typeof relative !== 'string' || !relative || typeof output !== 'string' || !output) throw Error('Invalid project license source/output path');
    const source = await regularWithin(repo, relative), bytes = await readFile(source);
    if (!bytes.length) throw Error(`Missing project license: ${relative}`);
    copies.push({ source, output }); notices.push({ source: relative, path: output, ...(spdx ? { spdx } : {}), ...(role ? { role } : {}), sha256: digest(bytes) });
  }
  // Require each pinned vendor's legal text independently: Prism core's MIT
  // cannot stand in for theme licenses/authors. Keep the source index too.
  // This is a completeness gate, not a legal opinion or license inference.
  const unresolved = [];
  for (const [component, notice, attributionOnly = false, pinnedSha256] of [
    ['fflate', 'src/vendor/fflate.LICENSE.txt'],
    ['zip', 'src/vendor/zip.LICENSE.txt'],
    ['Prism core', 'src/vendor/prism/LICENSE'],
    // Exact legal text from prism-themes 1.9.0 / 6de4d1dd; not core's MIT.
    ['Prism themes', 'src/vendor/prism/THEMES-LICENSE.txt', false, 'e2264658d7deb2bfb574e3d6c9cff84d0e081a6887694d46c3c091e6e15a1119'],
    ['Prism theme attribution', 'src/vendor/prism/THIRD-PARTY-NOTICES.txt', true],
    ['zip nested attribution', 'src/vendor/zip.THIRD-PARTY-NOTICES.txt', true],
    ['Prism source index', 'src/vendor/prism/README.md', true],
  ]) {
    try {
      const source = await regularWithin(engine, notice), bytes = await readFile(source);
      if (!bytes.toString('utf8').trim() || (!attributionOnly && !/(?:Permission is hereby granted|Redistribution and use in source and binary forms|Licensed under the Apache License)/.test(bytes.toString('utf8')))) throw Error('Unknown license text');
      if (pinnedSha256 && digest(bytes) !== pinnedSha256) throw Error('Pinned legal text differs');
      const output = `licenses/engine/${notice}`;
      copies.push({ source, output }); notices.push({ source: notice, path: output, sha256: digest(bytes) });
    } catch { unresolved.push(`${component}: ${notice}`); }
  }
  if (unresolved.length) throw Error(`Unresolved vendored license/attribution texts (restore from pinned upstream):\n${unresolved.join('\n')}`);
  // Preserve all embedded third-party headers, including minified vendor code,
  // PDF license sidecars and OpenCC provenance. Do not claim a legal opinion.
  for (const relative of await engineNoticeFiles(engine)) {
    const source = await regularWithin(engine, relative), bytes = await readFile(source);
    const output = `licenses/engine/source-notices/${relative}`;
    copies.push({ source, output }); notices.push({ source: `reader/engine/${relative}`, path: output, sha256: digest(bytes) });
  }
  if (shipped) for (const relative of shipped) if (!packages.some(pkg => pkg.path === relative && pkg.installed)) throw Error(`Unknown distributed package: ${relative}`);
  return { inventory: { lockSha256: digest(await readFile(path.join(web, 'package-lock.json'))), packages, notices, ...(shipped ? { scope: 'rollup-distribution', buildId: distribution.buildId, toolchainUnresolved } : {}) }, copies };
}
export async function writeLicenses(root, collected) {
  for (const { source, output } of collected.copies) {
    await mkdir(path.dirname(path.join(root, output)), { recursive: true });
    await copyFile(source, path.join(root, output));
  }
  await writeFile(path.join(root, 'licenses/inventory.json'), JSON.stringify(collected.inventory, null, 2) + '\n');
}
export async function verifyLicenses(root = DIST, collected, manifests) {
  const pair = manifests ?? await readManifests(root);
  const graph = await json(await regularWithin(path.join(root, 'app'), 'module-graph.json'));
  await verifyBuildGraph(graph, root);
  if (graph.buildId !== pair[0].buildId) throw Error('Module graph/build identity mismatch');
  const current = collected ?? await collectLicenses({ distribution: graph });
  const distributed = current.inventory.packages.filter(pkg => pkg.distributed).map(pkg => pkg.path).sort((a, b) => a.localeCompare(b, 'en'));
  if (current.inventory.scope !== 'rollup-distribution' || current.inventory.buildId !== graph.buildId || JSON.stringify(distributed) !== JSON.stringify(graph.packages)) throw Error('License/module distribution closure mismatch');
  for (const [index, side] of ['app', 'reader'].entries()) {
    const dir = path.join(root, side), manifest = pair[index];
    if (JSON.stringify(manifest.engine) !== JSON.stringify(graph.engine.files)) throw Error(`Engine/module graph mismatch: ${side}`);
    const graphFile = await regularWithin(dir, 'module-graph.json');
    if (JSON.stringify(await json(graphFile)) !== JSON.stringify(graph) || manifest.moduleGraph?.sha256 !== digest(await readFile(graphFile)) || manifest.moduleGraph?.path !== 'module-graph.json') throw Error(`Module graph manifest mismatch: ${side}`);
    const inventory = await json(await regularWithin(dir, 'licenses/inventory.json'));
    if (JSON.stringify(inventory) !== JSON.stringify(current.inventory) || JSON.stringify(manifest.licenses) !== JSON.stringify(inventory)) throw Error(`License inventory mismatch: ${side}`);
    for (const { source, output } of current.copies) if (digest(await readFile(await regularWithin(dir, output))) !== digest(await readFile(source))) throw Error(`License text mismatch: ${output}`);
  }
  return current.inventory;
}
if (isMain(import.meta)) verifyLicenses().then(() => console.log('Lock, installed closure and distributed notices verified')).catch(fail);
