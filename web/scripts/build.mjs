import path from 'node:path';
import { mkdtemp, writeFile, rename, rm, lstat } from 'node:fs/promises';
import { build } from 'vite';
import { WEB, DIST, requireInputs, publicConfig, commandMode, buildIdentity, resourceMap, readManifests, digest, fail } from './common.mjs';
import { copyEngine } from './copy-engine.mjs';
import { verifyEngine } from './verify-engine.mjs';
import { collectLicenses, writeLicenses, verifyLicenses } from './verify-licenses.mjs';
import { configureBuildEnvironment } from './build-environment.mjs';
import { sideBase } from '../src/security/origins.ts';
import { captureBuildGraph, distributionGraph, sameModuleGraph } from './build-graph.mjs';

// Preview is an in-memory real compilation, used only for module discovery.
// Final compilation receives the legally complete precache; neither SW source
// nor lifecycle is synthesized or changed by the toolchain.
function buildWorker(side, out, mode, buildId, origins, precache, write) {
  return build({
    configFile: false, mode, root: WEB, envDir: false, envPrefix: [], publicDir: false,
    define: { __WEB_BUILD__: JSON.stringify({ protocol: 1, buildId, ...origins }), __WEB_PRECACHE__: JSON.stringify(precache) },
    build: {
      target: 'es2022', outDir: out, emptyOutDir: false, copyPublicDir: false, write,
      lib: { entry: path.join(WEB, side === 'app' ? 'app/sw.ts' : 'reader-host/sw.ts'), formats: ['es'], fileName: () => 'sw.js' },
      rollupOptions: { output: { inlineDynamicImports: true } },
    },
  });
}

// Every first visit downloads the precache while it is also loading the reader. The client only
// opens EPUB, so the engine's other formats stay online-only, and so do the licence texts and what
// mapWebStyle (web-host.js) keeps off: code highlighting (prism) and Chinese conversion (opencc).
// Nothing an EPUB needs may be listed here; `fixed-layout.js` imports most of the `pdf-*.js` files.
const ONLINE_ONLY = [
  /^licenses\//,
  /^engine\/(?:dist\/pdf|opencc\/|UPSTREAM\.md$)/,
  /^engine\/src\/vendor\/(?:pdfjs\/|prism\/|fflate\.|.*\.txt$)/,
  /^engine\/src\/(?:pdf|mobi|mobi-footnotes|fb2|comic-book|opds|dict|uri-template|zen-comments|zen-reading-aids)\.js$/,
];
const neededOffline = file => !ONLINE_ONLY.some(pattern => pattern.test(file));
async function precacheFor(side, out, buildId) {
  // The graph contains final SW digests, so it is an audited non-precache
  // resource like the build manifest. This avoids a self-digest cycle.
  const assets = await resourceMap(out, new Set(['build-manifest.json', 'module-graph.json', 'sw.js', 'precache-manifest.json']));
  return { protocol: 1, buildId, resources: Object.entries(assets).filter(([file]) => neededOffline(file)).map(([file, sha256]) => ({ path: `${sideBase(side)}${file}`, sha256 })) };
}

async function main() {
  configureBuildEnvironment();
  // Preflight before identity/build: T01 has no business entry/SW/core. Missing dependencies
  // block with the full list, rather than a fabricated page or a partial build.
  await requireInputs();
  const mode = commandMode();
  const origins = publicConfig(mode);
  const buildId = await buildIdentity(origins);
  process.env.WEB_INTERNAL_BUILD_ID = buildId;
  const stage = await mkdtemp(path.join(WEB, '.staging-'));
  let backup;
  let published = false;
  try {
    const pages = [], previews = [];
    for (const side of ['app', 'reader']) {
      const result = await build({ configFile: path.join(WEB, `vite.${side}.ts`), mode, build: { outDir: path.join(stage, side) } });
      pages.push(await captureBuildGraph(result, { side, kind: 'page' }));
    }
    const engine = await copyEngine(path.join(stage, 'reader'));
    for (const side of ['app', 'reader']) {
      const out = path.join(stage, side);
      const discoveryPrecache = await precacheFor(side, out, buildId);
      const result = await buildWorker(side, out, mode, buildId, origins, discoveryPrecache, false);
      previews.push(await captureBuildGraph(result, { side, kind: 'sw' }));
    }
    const discoveryGraph = distributionGraph(buildId, [...pages, ...previews], engine);
    const licenses = await collectLicenses({ distribution: discoveryGraph });
    for (const side of ['app', 'reader']) await writeLicenses(path.join(stage, side), licenses);
    const workers = [];
    for (const [index, side] of ['app', 'reader'].entries()) {
      const out = path.join(stage, side);
      const precache = await precacheFor(side, out, buildId);
      await writeFile(path.join(out, 'precache-manifest.json'), JSON.stringify(precache, null, 2) + '\n');
      const result = await buildWorker(side, out, mode, buildId, origins, precache, true);
      const graph = await captureBuildGraph(result, { side, kind: 'sw' });
      if (!sameModuleGraph(previews[index], graph)) throw Error(`SW module graph changed after legal collection: ${side}`);
      workers.push(graph);
    }
    const graph = distributionGraph(buildId, [...pages, ...workers], engine);
    const graphText = JSON.stringify(graph, null, 2) + '\n';
    for (const side of ['app', 'reader']) {
      const out = path.join(stage, side);
      await writeFile(path.join(out, 'module-graph.json'), graphText);
      const manifest = { protocol: 1, buildId, mode, side, origin: origins[side === 'app' ? 'appOrigin' : 'readerOrigin'], ...origins, files: await resourceMap(out), engine, licenses: licenses.inventory, moduleGraph: { path: 'module-graph.json', sha256: digest(graphText) } };
      await writeFile(path.join(out, 'build-manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
    }
    const pair = await readManifests(stage);
    await verifyEngine(stage, pair);
    await verifyLicenses(stage, licenses, pair);
    // Check source bytes have not changed during the two builds.
    if (await buildIdentity(origins) !== buildId) throw Error('Inputs changed during build; retry after edits settle');
    let oldExists = false;
    try {
      const info = await lstat(DIST);
      if (!info.isDirectory() || info.isSymbolicLink()) throw Error('Refusing unsafe dist target');
      oldExists = true;
    } catch (error) { if (error.code !== 'ENOENT') throw error; }
    if (oldExists) {
      backup = await mkdtemp(path.join(WEB, '.dist-backup-'));
      await rename(DIST, path.join(backup, 'dist'));
    }
    try { await rename(stage, DIST); published = true; }
    catch (error) {
      if (backup) await rename(path.join(backup, 'dist'), DIST);
      throw error;
    }
    if (backup) await rm(backup, { recursive: true });
    console.log(`Published complete local dual-origin build ${buildId} to ${DIST}; no deployment performed`);
  } catch (error) {
    if (!published) console.error('No new build published; previous complete dist retained (if present)');
    throw error;
  } finally { if (!published) await rm(stage, { recursive: true, force: true }); }
}
main().catch(fail);
