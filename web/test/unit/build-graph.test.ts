import path from 'node:path';
import os from 'node:os';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { afterEach, expect, it } from 'vitest';
import { build } from 'vite';
import { captureBuildGraph, graphPackages, sameModuleGraph } from '../../scripts/build-graph.mjs';
import { digest } from '../../scripts/common.mjs';

const temporary: string[] = [];
afterEach(async () => { await Promise.all(temporary.splice(0).map(dir => rm(dir, { recursive: true, force: true }))); });
async function fixture() {
  const repo = await mkdtemp(path.join(os.tmpdir(), 'zen-read-graph-'));
  temporary.push(repo);
  const web = path.join(repo, 'web');
  await mkdir(path.join(web, 'app'), { recursive: true });
  await mkdir(path.join(web, 'node_modules/stackback'), { recursive: true });
  await writeFile(path.join(web, 'package.json'), '{}');
  await writeFile(path.join(web, 'app/main.ts'), 'export const local = true;');
  await writeFile(path.join(web, 'node_modules/stackback/package.json'), JSON.stringify({ version: '0.0.2', license: 'MIT' }));
  await writeFile(path.join(web, 'node_modules/stackback/index.js'), 'export const stack = true;');
  await writeFile(path.join(web, 'package-lock.json'), JSON.stringify({ packages: { 'node_modules/stackback': { version: '0.0.2', license: 'MIT', dev: true } } }));
  return { web, repo, side: 'app', kind: 'page' };
}
function output(ids: string[], imports: string[] = [], code = 'fixture output') {
  return { output: [{ type: 'chunk', fileName: 'assets/main.js', code, imports, dynamicImports: [], modules: Object.fromEntries(ids.map(id => [id, { renderedLength: 1 }])) }] };
}

it('仅以 Rollup chunk.modules 关联真实文件、最近 package.json、lock 路径和摘要，不读取源码推断图', async () => {
  const roots = await fixture();
  const graph = await captureBuildGraph(output([path.join(roots.web, 'app/main.ts'), path.join(roots.web, 'node_modules/stackback/index.js')]), roots);
  expect(graphPackages([graph])).toEqual(['node_modules/stackback']);
  expect(graph.chunks[0].sha256).toBe(digest('fixture output'));
  expect(graph.chunks[0].modules).toContainEqual(expect.objectContaining({ source: 'web/node_modules/stackback/index.js', packagePath: 'node_modules/stackback', packageJSON: 'web/node_modules/stackback/package.json', sha256: digest('export const stack = true;') }));
});

it('stackback 即使 installed/dev，未出现在 output modules 就不进入分发闭包', async () => {
  const roots = await fixture();
  expect(graphPackages([await captureBuildGraph(output([path.join(roots.web, 'app/main.ts')]), roots)])).toEqual([]);
});

it('CJS proxy 明确映射到真实文件，不能丢失 dev 包', async () => {
  const roots = await fixture();
  const graph = await captureBuildGraph(output(['\0' + path.join(roots.web, 'node_modules/stackback/index.js') + '?commonjs-proxy']), roots);
  expect(graphPackages([graph])).toEqual(['node_modules/stackback']);
});

it.each(['\0unknown-generated-code', 'unresolved-bare-package', '/tmp/outside-module.js'])('未知 module 或路径逃逸拒绝：%s', async id => {
  const roots = await fixture();
  await expect(captureBuildGraph(output([id]), roots)).rejects.toThrow();
});

it('外部 bare dependency 不允许冒充已闭合分发图', async () => {
  const roots = await fixture();
  await expect(captureBuildGraph(output([path.join(roots.web, 'app/main.ts')], ['stackback']), roots)).rejects.toThrow('External output dependency');
});

it('SW preview 与 final 可改变注入的 precache 字节，但 module 集必须严格一致', async () => {
  const roots = await fixture();
  const id = path.join(roots.web, 'app/main.ts');
  const preview = await captureBuildGraph(output([id]), roots);
  const final = await captureBuildGraph(output([id], [], 'final precache bytes'), roots);
  expect(sameModuleGraph(preview, final)).toBe(true);
  const changed = await captureBuildGraph(output([id, path.join(roots.web, 'node_modules/stackback/index.js')]), roots);
  expect(sameModuleGraph(preview, changed)).toBe(false);
});

it('精确 HTML inline-css proxy 映射到 shell HTML 源和摘要', async () => {
  const roots = await fixture();
  const html = '<!doctype html><style>body { color: navy; }</style>';
  await writeFile(path.join(roots.web, 'app/index.html'), html);
  const graph = await captureBuildGraph(output([path.join(roots.web, 'app/index.html') + '?html-proxy&inline-css&index=0.css']), roots);
  expect(graph.chunks[0].modules).toContainEqual(expect.objectContaining({ source: 'web/app/index.html', sha256: digest(html), generator: 'vite-css' }));
  expect(graphPackages([graph])).toEqual([]);
});

it.each([
  ['app/index.html', 'html-proxy&inline-css&index=-1.css'],
  ['app/index.html', 'html-proxy&inline-css&index=1.5.css'],
  ['app/index.html', 'html-proxy&inline-css&index=9007199254740992.css'],
  ['app/index.html', 'html-proxy&inline-css&index=0.css&raw'],
  ['app/index.html', 'html-proxy&inline-css&style-attr&index=0.css'],
  ['app/main.ts', 'html-proxy&inline-css&index=0.css'],
  ['src/arbitrary.html', 'html-proxy&inline-css&index=0.css'],
  ['node_modules/stackback/index.html', 'html-proxy&inline-css&index=0.css'],
])('拒绝非shell HTML、额外query和不合法数值：%s?%s', async (file, query) => {
  const roots = await fixture();
  if (file.endsWith('.html')) {
    await mkdir(path.dirname(path.join(roots.web, file)), { recursive: true });
    await writeFile(path.join(roots.web, file), '<style>body { color: red; }</style>');
  }
  await expect(captureBuildGraph(output([path.join(roots.web, file) + '?' + query]), roots)).rejects.toThrow();
});

it('HTML proxy 仍拒绝不存在文件、虚拟包装及仓库外路径', async () => {
  const roots = await fixture();
  const suffix = '?html-proxy&inline-css&index=0.css';
  await writeFile(path.join(roots.web, 'app/index.html'), '<style>body { color: red; }</style>');
  await mkdir(path.join(roots.web, 'src'), { recursive: true });
  await writeFile(path.join(roots.web, 'src/arbitrary.html'), '<style>body { color: red; }</style>');
  for (const id of [path.join(roots.web, 'app/missing.html') + suffix, '\0' + path.join(roots.web, 'app/index.html') + suffix, `${roots.web}/app/../src/arbitrary.html${suffix}`, path.join(roots.repo, '../outside.html') + suffix]) {
    await expect(captureBuildGraph(output([id]), roots)).rejects.toThrow();
  }
});

it('真实 Vite7 Rollup 输出的 inline style proxy 可归属，不修改 shell styles', async () => {
  const roots = await fixture();
  const html = '<!doctype html><html><head><style>body { color: navy; }</style></head><body><script type="module" src="./main.ts"></script></body></html>';
  await writeFile(path.join(roots.web, 'app/index.html'), html);
  const runtime = "document.body.setAttribute('data-graph-fixture', 'ready');";
  await writeFile(path.join(roots.web, 'app/main.ts'), runtime);
  const result = await build({
    configFile: false, root: path.join(roots.web, 'app'), envDir: false, envPrefix: [], publicDir: false, logLevel: 'silent',
    build: { write: false, minify: false, modulePreload: false },
  });
  const graph = await captureBuildGraph(result, roots);
  expect(graph.chunks.flatMap(chunk => chunk.modules)).toContainEqual(expect.objectContaining({ source: 'web/app/index.html', generator: 'vite-css', sha256: digest(html) }));
  expect(graph.chunks.flatMap(chunk => chunk.modules)).toContainEqual(expect.objectContaining({ source: 'web/app/main.ts', sha256: digest(runtime) }));
});
