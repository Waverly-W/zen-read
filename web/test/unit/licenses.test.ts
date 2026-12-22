import path from 'node:path';
import os from 'node:os';
import { copyFile, mkdir, mkdtemp, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { afterEach, describe, expect, it } from 'vitest';
import { buildIdentity, digest, REPO, WEB } from '../../scripts/common.mjs';
import { collectLicenses, writeLicenses } from '../../scripts/verify-licenses.mjs';

const temporary: string[] = [];
const projectTexts = [
  ['LICENSE', 'licenses/project/GPL-3.0.txt'],
  ['packages/sync-core/LICENSE', 'licenses/sync-core/LICENSE'],
  ['feature/settings/src/main/assets/licenses/foliate-js-MIT.txt', 'licenses/engine/foliate-js-MIT.txt'],
  ['feature/settings/src/main/assets/licenses/Apache-2.0.txt', 'licenses/engine/Apache-2.0.txt'],
  ['reader/engine/src/main/assets/reader/UPSTREAM.md', 'licenses/engine/UPSTREAM.txt'],
  ['LICENSES/Anx-Reader-MIT.txt', 'licenses/engine/Anx-Reader-MIT.txt'],
  ['NOTICE', 'licenses/project/NOTICE.txt'],
] as const;
const vendorTexts = [
  ['fflate', 'src/vendor/fflate.LICENSE.txt'],
  ['zip', 'src/vendor/zip.LICENSE.txt'],
  ['Prism core', 'src/vendor/prism/LICENSE'],
  ['Prism themes', 'src/vendor/prism/THEMES-LICENSE.txt'],
] as const;
const vendorAttributions = [
  ['Prism theme attribution', 'src/vendor/prism/THIRD-PARTY-NOTICES.txt'],
  ['zip nested attribution', 'src/vendor/zip.THIRD-PARTY-NOTICES.txt'],
  ['Prism source index', 'src/vendor/prism/README.md'],
] as const;
const thirdPartyNames = ['ThirdPartyNoticeText.txt', 'ThirdPartyNotices.txt', 'THIRD-PARTY-NOTICES.txt', 'third_party_notice_text.txt'];
const origins = { appOrigin: 'https://app.example', readerOrigin: 'https://reader.example' };

async function put(root: string, relative: string, text: string | Uint8Array) {
  const file = path.join(root, relative);
  await mkdir(path.dirname(file), { recursive: true });
  await writeFile(file, text);
}

async function fixture() {
  const repo = await mkdtemp(path.join(os.tmpdir(), 'zen-read-licenses-'));
  temporary.push(repo);
  const web = path.join(repo, 'web');
  const engine = path.join(repo, 'reader/engine/src/main/assets/reader');
  for (const dir of ['src', 'app', 'reader-host', 'scripts', 'node_modules/typescript', 'node_modules/esbuild', 'node_modules/@esbuild/linux-x64']) await mkdir(path.join(web, dir), { recursive: true });
  await mkdir(path.join(repo, 'packages/sync-core/src'), { recursive: true });
  for (const [source] of projectTexts) {
    await mkdir(path.dirname(path.join(repo, source)), { recursive: true });
    // T03 is not implemented: model its GPL contract only inside this fixture,
    // using the existing root GPL verbatim, never a real sync-core placeholder.
    const original = source === 'packages/sync-core/LICENSE' ? 'LICENSE' : source;
    await copyFile(path.join(REPO, original), path.join(repo, source));
  }
  await put(engine, 'src/book.js', '// isolated fixture engine\n');
  // Most prepared inputs are explicitly synthetic, not upstream restorations.
  // The theme license is the restored pinned text: arbitrary MIT must fail.
  const fixtureLicense = await readFile(path.join(REPO, 'LICENSES/Anx-Reader-MIT.txt'));
  for (const [, relative] of vendorTexts) {
    const text = relative.endsWith('/THEMES-LICENSE.txt')
      ? await readFile(path.join(REPO, 'reader/engine/src/main/assets/reader', relative))
      : fixtureLicense;
    await put(engine, relative, text);
  }
  for (const [, relative] of vendorAttributions) await put(engine, relative, 'Synthetic attribution/index fixture; not an upstream legal text.\n');
  await put(engine, 'dist/pdf.LICENSE.txt', fixtureLicense);
  const packageDir = path.join(web, 'node_modules/typescript');
  const pkg = JSON.parse(await readFile(path.join(WEB, 'node_modules/typescript/package.json'), 'utf8'));
  await put(packageDir, 'package.json', JSON.stringify({ version: pkg.version, license: pkg.license }));
  await copyFile(path.join(WEB, 'node_modules/typescript/LICENSE.txt'), path.join(packageDir, 'LICENSE.txt'));
  const thirdPartyText = await readFile(path.join(WEB, 'node_modules/typescript/ThirdPartyNoticeText.txt'));
  for (const name of thirdPartyNames) await put(packageDir, name, thirdPartyText);
  const esbuild = {
    name: 'esbuild', version: '0.25.12', license: 'MIT',
    repository: { type: 'git', url: 'git+https://github.com/evanw/esbuild.git' },
    optionalDependencies: { '@esbuild/linux-x64': '0.25.12' },
  };
  const platform = {
    name: '@esbuild/linux-x64', version: '0.25.12', license: 'MIT',
    repository: esbuild.repository,
  };
  await put(web, 'node_modules/esbuild/package.json', JSON.stringify(esbuild));
  await put(web, 'node_modules/esbuild/LICENSE.md', 'esbuild parent license\n');
  await put(web, 'node_modules/@esbuild/linux-x64/package.json', JSON.stringify(platform));
  await put(web, 'node_modules/@esbuild/linux-x64/README.md', 'platform package\n');
  const dependencies = { typescript: pkg.version, esbuild: esbuild.version };
  await put(web, 'package.json', JSON.stringify({ devDependencies: dependencies }));
  await put(web, 'package-lock.json', JSON.stringify({ lockfileVersion: 3, packages: {
    '': { devDependencies: dependencies },
    'node_modules/typescript': { version: pkg.version, license: pkg.license, integrity: 'isolated-fixture' },
    'node_modules/esbuild': { version: esbuild.version, license: esbuild.license, integrity: 'isolated-fixture', optionalDependencies: esbuild.optionalDependencies },
    'node_modules/@esbuild/linux-x64': { version: platform.version, license: platform.license, integrity: 'isolated-fixture', optional: true },
  } }));
  return { repo, web, engine };
}

afterEach(async () => {
  await Promise.all(temporary.splice(0).map(dir => rm(dir, { recursive: true, force: true })));
});

describe('实际分发的许可与归属文本', () => {
  it('逐字复制已有 Anx MIT 和包含 OpenCC 归属的项目 NOTICE，混合 NOTICE 不标成 MIT', async () => {
    const roots = await fixture();
    const collected = await collectLicenses(roots);
    const output = path.join(roots.repo, 'output');
    await writeLicenses(output, collected);
    for (const [source, target] of projectTexts) {
      const original = await readFile(path.join(REPO, source === 'packages/sync-core/LICENSE' ? 'LICENSE' : source));
      expect(await readFile(path.join(output, target))).toEqual(original);
      expect(collected.inventory.notices).toContainEqual(expect.objectContaining({ source, path: target, sha256: digest(original) }));
    }
    expect(collected.inventory.notices.find(item => item.source === 'LICENSES/Anx-Reader-MIT.txt')).toMatchObject({ spdx: 'MIT', role: 'reader-engine-copyright-and-license' });
    const notice = collected.inventory.notices.find(item => item.source === 'NOTICE');
    expect(notice).toMatchObject({ role: 'project-and-upstream-attribution' });
    expect(notice).not.toHaveProperty('spdx');
  });

  it('npm 清单及复制同时包含 LICENSE 与 TypeScript 第三方 notices 的常见命名', async () => {
    const roots = await fixture();
    const collected = await collectLicenses(roots);
    const output = path.join(roots.repo, 'output');
    await writeLicenses(output, collected);
    const texts = collected.inventory.packages.find(pkg => pkg.path === 'node_modules/typescript')!.texts;
    expect(texts.map(item => item.path).sort()).toEqual(['LICENSE.txt', ...thirdPartyNames].map(name => `licenses/npm/typescript/${name}`).sort());
    for (const { path: target, sha256 } of texts) {
      const original = await readFile(path.join(roots.web, 'node_modules/typescript', path.basename(target)));
      expect(await readFile(path.join(output, target))).toEqual(original);
      expect(sha256).toBe(digest(original));
    }
  });

  it('esbuild 平台包从精确匹配的 parent LICENSE.md 收集并保留平台路径', async () => {
    const roots = await fixture();
    const collected = await collectLicenses(roots);
    const platform = collected.inventory.packages.find(pkg => pkg.path === 'node_modules/@esbuild/linux-x64')!;
    expect(platform.texts).toContainEqual({
      path: 'licenses/npm/@esbuild/linux-x64/LICENSE.md',
      sha256: digest(Buffer.from('esbuild parent license\n')),
      licenseSource: 'node_modules/esbuild/LICENSE.md',
    });
  });

  it.each(['version', 'repository'] as const)('esbuild 平台包 %s 与 parent 不匹配时拒绝关联许可', async field => {
    const roots = await fixture();
    const file = path.join(roots.web, 'node_modules/@esbuild/linux-x64/package.json');
    const platform = JSON.parse(await readFile(file, 'utf8'));
    platform[field] = field === 'version' ? '0.25.11' : { type: 'git', url: 'https://example.invalid/esbuild.git' };
    await writeFile(file, JSON.stringify(platform));
    if (field === 'version') {
      const lockFile = path.join(roots.web, 'package-lock.json');
      const lock = JSON.parse(await readFile(lockFile, 'utf8'));
      lock.packages['node_modules/@esbuild/linux-x64'].version = platform.version;
      await writeFile(lockFile, JSON.stringify(lock));
    }
    await expect(collectLicenses(roots)).rejects.toThrow('Platform package does not match esbuild parent');
  });

  it.each([...vendorTexts, ...vendorAttributions])('缺少 %s 的真实文本仍明确拒绝，不以通用许可代替', async (component, relative) => {
    const roots = await fixture();
    await rm(path.join(roots.engine, relative));
    await expect(collectLicenses(roots)).rejects.toThrow(`${component}: ${relative}`);
  });

  it('任意其他 MIT 不能冒充固定 prism-themes 1.9.0 许可', async () => {
    const roots = await fixture();
    await copyFile(path.join(roots.engine, 'src/vendor/prism/LICENSE'), path.join(roots.engine, 'src/vendor/prism/THEMES-LICENSE.txt'));
    await expect(collectLicenses(roots)).rejects.toThrow('Prism themes: src/vendor/prism/THEMES-LICENSE.txt');
  });

  it('core MIT 存在也不能掩盖空主题许可或归属', async () => {
    for (const relative of ['src/vendor/prism/THEMES-LICENSE.txt', 'src/vendor/prism/THIRD-PARTY-NOTICES.txt', 'src/vendor/zip.THIRD-PARTY-NOTICES.txt', 'src/vendor/prism/README.md']) {
      const roots = await fixture();
      await writeFile(path.join(roots.engine, relative), '');
      await expect(collectLicenses(roots)).rejects.toThrow(relative);
    }
  });

  it('固定收录主题许可、归属和 README，逐字分发且不冒认 core MIT 作者', async () => {
    const roots = await fixture();
    const collected = await collectLicenses(roots);
    const output = path.join(roots.repo, 'output');
    await writeLicenses(output, collected);
    for (const relative of ['src/vendor/prism/THEMES-LICENSE.txt', ...vendorAttributions.map(([, relative]) => relative)]) {
      const original = await readFile(path.join(roots.engine, relative));
      const target = `licenses/engine/${relative}`;
      expect(await readFile(path.join(output, target))).toEqual(original);
      expect(collected.inventory.notices).toContainEqual({ source: relative, path: target, sha256: digest(original) });
    }
  });

  it.each(['LICENSES/Anx-Reader-MIT.txt', 'NOTICE'])('拒绝空项目法律文本 %s', async relative => {
    const roots = await fixture();
    await writeFile(path.join(roots.repo, relative), '');
    await expect(collectLicenses(roots)).rejects.toThrow(`Missing project license: ${relative}`);
  });

  it('LICENSE 存在也不能掩盖空 ThirdPartyNoticeText', async () => {
    const roots = await fixture();
    await writeFile(path.join(roots.web, 'node_modules/typescript/ThirdPartyNoticeText.txt'), '');
    await expect(collectLicenses(roots)).rejects.toThrow('Empty license text: node_modules/typescript/ThirdPartyNoticeText.txt');
  });
});

describe('D01 分发闭包与工具链缺文分层', () => {
  async function withStackback() {
    const roots = await fixture();
    await put(roots.web, 'node_modules/stackback/package.json', JSON.stringify({ name: 'stackback', version: '0.0.2', license: 'MIT' }));
    await put(roots.web, 'node_modules/stackback/index.js', 'export const fixture = true;\n');
    const file = path.join(roots.web, 'package-lock.json');
    const lock = JSON.parse(await readFile(file, 'utf8'));
    lock.packages['node_modules/stackback'] = { version: '0.0.2', license: 'MIT', integrity: 'fixture-only', dev: true };
    await writeFile(file, JSON.stringify(lock));
    return roots;
  }
  it('无真实分发scope时仍维持原完整许可gate，不能默认豁免 stackback', async () => {
    await expect(collectLicenses(await withStackback())).rejects.toThrow('Missing license text: node_modules/stackback');
  });


  it('stackback 未分发时显式报告缺文，且不复制开发工具源码或法律文本', async () => {
    const roots = await withStackback();
    const collected = await collectLicenses({ ...roots, distribution: { buildId: '0123456789abcdef', packages: [] } });
    expect(collected.inventory.toolchainUnresolved).toContainEqual(expect.objectContaining({ path: 'node_modules/stackback', reason: 'Missing license text' }));
    expect(collected.inventory.packages.find(pkg => pkg.path === 'node_modules/stackback')).toMatchObject({ distributed: false, installed: true });
    expect(collected.copies.some(item => item.output.startsWith('licenses/npm/'))).toBe(false);
  });

  it('即使 lock 标 dev，只要实际打入 stackback 就必须拒绝缺全文', async () => {
    const roots = await withStackback();
    await expect(collectLicenses({ ...roots, distribution: { buildId: '0123456789abcdef', packages: ['node_modules/stackback'] } })).rejects.toThrow('Missing license text: node_modules/stackback');
  });

  it('分发包逐字保留全部 LICENSE 和 NOTICE，非分发包只留 metadata', async () => {
    const roots = await fixture();
    const collected = await collectLicenses({ ...roots, distribution: { buildId: '0123456789abcdef', packages: ['node_modules/typescript'] } });
    expect(collected.copies.filter(item => item.output.startsWith('licenses/npm/')).map(item => item.output).sort()).toEqual(['LICENSE.txt', ...thirdPartyNames].map(name => `licenses/npm/typescript/${name}`).sort());
    expect(collected.inventory.packages.find(pkg => pkg.path === 'node_modules/esbuild')).toMatchObject({ distributed: false });
  });
});

describe('构建身份覆盖分发法律文本', () => {
  it.each([
    'LICENSES/Anx-Reader-MIT.txt', 'NOTICE',
    'web/node_modules/typescript/ThirdPartyNoticeText.txt',
    'reader/engine/src/main/assets/reader/dist/pdf.LICENSE.txt',
    'reader/engine/src/main/assets/reader/src/vendor/prism/LICENSE',
    'reader/engine/src/main/assets/reader/src/vendor/prism/THEMES-LICENSE.txt',
    'reader/engine/src/main/assets/reader/src/vendor/prism/THIRD-PARTY-NOTICES.txt',
    'reader/engine/src/main/assets/reader/src/vendor/prism/README.md',
  ])('%s 只改内容就改变 buildId，恢复后保持确定性', async relative => {
    const roots = await fixture();
    const file = path.join(roots.repo, relative);
    const original = await readFile(file);
    const before = await buildIdentity(origins, roots);
    await writeFile(file, Buffer.concat([original, Buffer.from('\nfixture revision\n')]));
    expect(await buildIdentity(origins, roots)).not.toBe(before);
    await writeFile(file, original);
    expect(await buildIdentity(origins, roots)).toBe(before);
  });

  it('npm 分发许可仅改变相对路径、内容不变也改变 buildId', async () => {
    const roots = await fixture();
    const before = await buildIdentity(origins, roots);
    await rename(path.join(roots.web, 'node_modules/typescript/ThirdPartyNoticeText.txt'), path.join(roots.web, 'node_modules/typescript/ThirdPartyNotice.txt'));
    expect(await buildIdentity(origins, roots)).not.toBe(before);
  });
});
