import path from 'node:path';
import { readFile } from 'node:fs/promises';
import { WEB, REPO, ENGINE, slash, digest, json, regularWithin, engineFiles } from './common.mjs';

const generatedByVite = new Set(['\0commonjsHelpers.js', '\0vite/modulepreload-polyfill.js', '\0vite/preload-helper.js']);
const cjsQueries = new Set(['commonjs-proxy', 'commonjs-es-import', 'commonjs-exports', 'commonjs-module', 'commonjs-entry', 'commonjs-wrapped']);
const compare = (a, b) => a.localeCompare(b, 'en');
const inside = (root, file) => file.startsWith(path.resolve(root) + path.sep);
const portable = (id, repo) => id.replaceAll(path.resolve(repo) + path.sep, '<repo>/');
const restore = (id, repo) => id.replaceAll('<repo>/', path.resolve(repo) + path.sep);

async function moduleOrigin(id, { web = WEB, repo = REPO, engine = ENGINE } = {}) {
  let source = id, generator;
  if (generatedByVite.has(id)) {
    // These exact virtual IDs are emitted by the pinned Vite implementation,
    // including its bundled CommonJS plugin. Attribute generated code to that
    // real installed source and its lock/legal entry, never to an unknown bucket.
    source = path.join(web, 'node_modules/vite/dist/node/chunks/config.js');
    generator = 'vite';
  } else {
    const virtual = source.startsWith('\0');
    if (virtual) source = source.slice(1);
    const queryAt = source.indexOf('?');
    if (queryAt !== -1) {
      const query = source.slice(queryAt + 1);
      const htmlCss = /^html-proxy&inline-css&index=(\d+)\.css$/.exec(query);
      source = source.slice(0, queryAt);
      if (htmlCss) {
        // Vite's inline module index is not a source-code graph inference.
        // Accept only this exact producer shape and real shell HTML origins;
        // never treat arbitrary queries, virtual IDs or npm files as HTML CSS.
        if (virtual || !Number.isSafeInteger(Number(htmlCss[1])) || source !== path.resolve(source) || !source.endsWith('.html') || ![path.join(web, 'app'), path.join(web, 'reader-host')].some(root => inside(root, source))) throw Error(`Invalid HTML CSS proxy origin/index: ${id}`);
        generator = 'vite-css';
      } else if (!cjsQueries.has(query) && !(!virtual && ['raw', 'url', 'used'].includes(query))) throw Error(`Unknown module query: ${id}`);
    } else if (virtual) throw Error(`Unknown virtual module: ${id}`);
  }
  if (!path.isAbsolute(source) || !inside(repo, source)) throw Error(`Unknown/escaping module origin: ${id}`);
  source = await regularWithin(repo, slash(path.relative(repo, source)));
  const inNpm = inside(path.join(web, 'node_modules'), source);
  const local = [path.join(web, 'app'), path.join(web, 'reader-host'), path.join(web, 'src'), path.join(repo, 'packages/sync-core/src'), engine].some(root => inside(root, source));
  if (!inNpm && !local) throw Error(`Unapproved local module origin: ${id}`);
  const row = { id: portable(id, repo), source: slash(path.relative(repo, source)), sha256: digest(await readFile(source)) };
  if (generator) row.generator = generator;
  if (inNpm) {
    // Walk from the actual module to the nearest package.json; nested packages
    // must have their own matching lock entry, not borrow an ancestor's license.
    let dir = path.dirname(source), metadata;
    while (inside(web, dir)) {
      try { metadata = await json(await regularWithin(dir, 'package.json')); break; }
      catch (error) { if (error.code !== 'ENOENT') throw error; }
      dir = path.dirname(dir);
    }
    const relative = slash(path.relative(web, dir));
    const entry = (await json(path.join(web, 'package-lock.json'))).packages?.[relative];
    if (!metadata || !entry || entry.link || metadata.version !== entry.version || metadata.license !== entry.license) throw Error(`Module package/lock mismatch: ${id}`);
    row.packagePath = relative;
    row.packageJSON = slash(path.relative(repo, path.join(dir, 'package.json')));
    row.packageJSONSha256 = digest(await readFile(path.join(dir, 'package.json')));
    row.version = entry.version;
  }
  return row;
}

export async function captureBuildGraph(result, options = {}) {
  const outputs = (Array.isArray(result) ? result : [result]).flatMap(item => {
    if (!Array.isArray(item?.output)) throw Error('Expected a completed Rollup output, not a watcher');
    return item.output;
  });
  const chunks = outputs.filter(item => item.type === 'chunk');
  if (!chunks.length) throw Error('Empty Rollup chunk graph');
  const names = new Set(chunks.map(chunk => chunk.fileName));
  const rows = [];
  for (const chunk of chunks) {
    for (const target of [...chunk.imports, ...chunk.dynamicImports]) if (!names.has(target)) throw Error(`External output dependency: ${target}`);
    const modules = [];
    for (const id of Object.keys(chunk.modules).sort(compare)) modules.push(await moduleOrigin(id, options));
    if (!modules.length) throw Error(`Unattributed output chunk: ${chunk.fileName}`);
    rows.push({ file: chunk.fileName, sha256: digest(chunk.code), imports: [...chunk.imports].sort(compare), dynamicImports: [...chunk.dynamicImports].sort(compare), modules });
  }
  return { side: options.side, kind: options.kind, chunks: rows.sort((a, b) => compare(a.file, b.file)) };
}

export function graphPackages(builds) {
  return [...new Set(builds.flatMap(build => build.chunks.flatMap(chunk => chunk.modules.flatMap(module => module.packagePath ? [module.packagePath] : []))))].sort(compare);
}

export function sameModuleGraph(before, after) {
  // Precache injection can change emitted SW bytes, never its legal closure.
  const shape = build => ({ ...build, chunks: build.chunks.map(({ sha256, ...chunk }) => chunk) });
  return JSON.stringify(shape(before)) === JSON.stringify(shape(after));
}

export function distributionGraph(buildId, builds, engineFiles) {
  const runtimeImports = ['engine/src/web-host.js', 'engine/src/book.js'];
  for (const file of runtimeImports) if (!engineFiles.some(item => item.output === file)) throw Error(`Missing explicit runtime import: ${file}`);
  return { protocol: 1, buildId, builds, packages: graphPackages(builds), engine: { side: 'reader', files: engineFiles, runtimeImports } };
}

export async function verifyBuildGraph(graph, root, options = {}) {
  const repo = options.repo ?? REPO, web = options.web ?? WEB, engine = options.engine ?? ENGINE;
  if (graph?.protocol !== 1 || !/^[0-9a-f]{16}$/.test(graph.buildId)) throw Error('Invalid module graph identity');
  if (JSON.stringify(graph.builds.map(build => `${build.side}/${build.kind}`).sort(compare)) !== JSON.stringify(['app/page', 'app/sw', 'reader/page', 'reader/sw'])) throw Error('Incomplete dual-origin/SW module graph');
  for (const build of graph.builds) {
    for (const chunk of build.chunks) {
      if (!chunk.modules.length) throw Error(`Unattributed persisted chunk: ${chunk.file}`);
      const bytes = await readFile(await regularWithin(path.join(root, build.side), chunk.file));
      if (digest(bytes) !== chunk.sha256) throw Error(`Graph chunk digest mismatch: ${build.side}/${chunk.file}`);
      const names = new Set(build.chunks.map(item => item.file));
      for (const target of [...chunk.imports, ...chunk.dynamicImports]) if (!names.has(target)) throw Error(`External output dependency: ${target}`);
      for (const row of chunk.modules) {
        const actual = await moduleOrigin(restore(row.id, repo), { web, repo, engine });
        if (JSON.stringify(actual) !== JSON.stringify(row)) throw Error(`Module origin/digest mismatch: ${row.id}`);
      }
    }
    if (!build.chunks.length) throw Error('Empty persisted Rollup graph');
  }
  if (JSON.stringify(graph.packages) !== JSON.stringify(graphPackages(graph.builds))) throw Error('Graph package closure mismatch');
  if (graph.engine?.side !== 'reader' || !Array.isArray(graph.engine.files)) throw Error('Missing copied engine graph');
  const expectedEngine = [];
  for (const source of await engineFiles(engine)) expectedEngine.push({ source, output: `engine/${source}`, sha256: digest(await readFile(await regularWithin(engine, source))) });
  if (JSON.stringify(graph.engine.files) !== JSON.stringify(expectedEngine)) throw Error('Copied engine graph is not the complete static closure');
  if (JSON.stringify(graph.engine.runtimeImports) !== JSON.stringify(['engine/src/web-host.js', 'engine/src/book.js'])) throw Error('Runtime import closure mismatch');
  for (const row of graph.engine.files) {
    if (row.output !== `engine/${row.source}`) throw Error('Engine graph path mismatch');
    const source = await regularWithin(engine, row.source);
    const output = await regularWithin(path.join(root, 'reader'), row.output);
    if (digest(await readFile(source)) !== row.sha256 || digest(await readFile(output)) !== row.sha256) throw Error(`Engine graph digest mismatch: ${row.source}`);
  }
  for (const file of graph.engine.runtimeImports) if (!graph.engine.files.some(row => row.output === file)) throw Error(`Missing explicit runtime import: ${file}`);
  return graph;
}
