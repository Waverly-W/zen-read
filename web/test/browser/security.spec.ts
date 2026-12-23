import { test, expect, type BrowserContext, type Frame, type Page } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import path from 'node:path';

const fixture = (name: string) => path.join(process.cwd(), 'test/fixtures/epub', name);
const readerOrigin = 'http://localhost:4174';

async function guardNetwork(context: BrowserContext): Promise<string[]> {
  const requests: string[] = [];
  context.on('request', request => {
    const url = new URL(request.url());
    if (['http:', 'https:'].includes(url.protocol) && !['http://localhost:4173', readerOrigin].includes(url.origin)) requests.push(url.href);
  });
  // A regression must be recorded, but must not actually send book data outside the test.
  await context.route('https://external.invalid/**', route => route.abort('blockedbyclient'));
  return requests;
}

async function openFixture(page: Page, name: string): Promise<void> {
  await page.goto('/app/m0.html');
  await expect(page.locator('#open-book')).toBeEnabled();
  await page.locator('#book-file').setInputFiles(fixture(name));
  await page.locator('#open-book').click();
}

async function chapter(page: Page, name: string): Promise<Frame> {
  let rendered: Frame | undefined;
  await expect.poll(async () => {
    for (const frame of page.frames().filter(item => item.url().startsWith('blob:'))) {
      if (await frame.locator('#cjk').count()) {
        rendered = frame;
        return frame.locator('#cjk').innerText();
      }
    }
    return '';
  }, { timeout: 30_000, message: `${name} must expose real chapter text` }).toBe('这是用于真实阅读验收的中文段落。');
  if (!rendered) throw new Error('Real EPUB chapter frame missing');
  return rendered;
}

async function loadedImage(frame: Frame, selector: string): Promise<void> {
  await expect.poll(() => frame.locator(selector).evaluate(image => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0)).toBe(true);
}

async function noScriptEffects(page: Page, frame: Frame): Promise<void> {
  await expect(frame.locator('#security-compromised')).toHaveCount(0);
  for (const surface of [page.mainFrame(), ...page.frames().filter(item => item !== page.mainFrame())]) {
    expect(await surface.evaluate(() => Reflect.get(window, '__M0_ATTACK__') === true)).toBe(false);
  }
}

async function rejectedWithoutChapter(page: Page, code: 'ENGINE_ERROR' | 'CHAPTER_LOAD_FAILED' = 'ENGINE_ERROR'): Promise<void> {
  // Keep chapter resource policy failures distinct from archive budget failures.
  await expect(page.locator('#reader-state')).toHaveText(new RegExp(`^(?:打开失败|阅读器错误)：${code}$`), { timeout: 30_000 });
  await expect.poll(async () => {
    let count = 0;
    for (const frame of page.frames().filter(item => item.url().startsWith('blob:'))) count += await frame.locator('#cjk').count();
    return count;
  }).toBe(0);
}

test.describe('真实File/controller/reader安全边界（无替身engine）', () => {
  // Route gates must observe actual engine/worker requests, not a warm SW cache.
  test.use({ serviceWorkers: 'block' });
  test.setTimeout(60_000);

  test('合法EPUB仍能渲染中文、包内PNG及真实本地字体', async ({ page, context }) => {
    const requests = await guardNetwork(context);
    await openFixture(page, 'm0.epub');
    const frame = await chapter(page, 'm0.epub');
    await loadedImage(frame, '#local-pixel');
    const font = await frame.evaluate(async () => {
      const loaded = await document.fonts.load('18px Demo', 'Local font probe Zen');
      await document.fonts.ready;
      return loaded.map(face => ({ family: face.family, status: face.status }));
    });
    expect(font).toContainEqual({ family: 'Demo', status: 'loaded' });
    expect(requests).toEqual([]);
  });

  test('正文script与图片事件不能执行，但同一章节和图片仍可读', async ({ page, context }) => {
    const requests = await guardNetwork(context);
    await openFixture(page, 'attack-script.epub');
    const frame = await chapter(page, 'attack-script.epub');
    await loadedImage(frame, '#script-event-probe');
    await noScriptEffects(page, frame);
    expect(requests).toEqual([]);
  });

  test('含script/onload的SVG确实经正文img加载并保留可见图形', async ({ page, context }) => {
    const requests = await guardNetwork(context);
    await openFixture(page, 'attack-svg-script.epub');
    const frame = await chapter(page, 'attack-svg-script.epub');
    await loadedImage(frame, '#svg-probe');
    // Inspect rendered pixels, not the SVG source or the existence of an unused ZIP entry.
    const pixel = await frame.locator('#svg-probe').evaluate(image => {
      const canvas = document.createElement('canvas'); canvas.width = 16; canvas.height = 16;
      const context = canvas.getContext('2d');
      if (!context || !(image instanceof HTMLImageElement)) throw new Error('Missing image/canvas');
      context.drawImage(image, 0, 0, 16, 16);
      return [...context.getImageData(8, 8, 1, 1).data];
    });
    expect(pixel).toEqual([0, 128, 0, 255]);
    await noScriptEffects(page, frame);
    expect(requests).toEqual([]);
  });

  test('srcset外部候选被清除，合法src实际解码且不访问远端', async ({ page, context }) => {
    const requests = await guardNetwork(context);
    await openFixture(page, 'attack-srcset.epub');
    const frame = await chapter(page, 'attack-srcset.epub');
    await loadedImage(frame, '#srcset-probe');
    expect(await frame.locator('#srcset-probe').evaluate(image => ({
      srcset: image.getAttribute('srcset'),
      local: image instanceof HTMLImageElement && image.currentSrc.startsWith('blob:'),
    }))).toEqual({ srcset: null, local: true });
    expect(requests).toEqual([]);
  });

  for (const name of ['attack-css.epub', 'attack-css-remote.epub', 'attack-font.epub', 'attack-svg.epub']) {
    test(`${name}：拒绝危险资源而非渲染或发出远端请求`, async ({ page, context }) => {
      const requests = await guardNetwork(context);
      await openFixture(page, name);
      await rejectedWithoutChapter(page, 'CHAPTER_LOAD_FAILED');
      expect(requests).toEqual([]);
    });
  }

  for (const name of ['budget-ratio.epub', 'budget-entries.epub', 'budget-resource-header.epub']) {
    test(`${name}：真实ZIP经实际worker拒绝预算，再由完整开书链路拒绝`, async ({ page, context }) => {
      const requests = await guardNetwork(context);
      const encoded = (await readFile(fixture(name))).toString('base64');
      await page.goto('/app/m0.html');
      await expect(page.locator('#open-book')).toBeEnabled();
      const reader = page.frames().find(frame => frame.url().startsWith(readerOrigin));
      if (!reader) throw new Error('Real reader host frame missing');
      const result = await reader.evaluate(async ({ encoded, name }) => {
        const modulePath = '/engine/src/web-archive.js';
        // This exercises the served browser module/Worker boundary. A static Node
        // import would run a different platform and cannot construct its real Worker.
        const { createArchive } = await import(/* @vite-ignore */ modulePath);
        const bytes = Uint8Array.from(atob(encoded), character => character.charCodeAt(0));
        let archive;
        try {
          archive = await createArchive(new File([bytes], name, { type: 'application/epub+zip' }));
          return 'ACCEPTED';
        } catch (error) { return error instanceof Error ? error.message : 'NON_ERROR_REJECTION'; }
        finally { archive?.destroy(); }
      }, { encoded, name });
      expect(result).toBe('ARCHIVE_LIMIT');
      await page.locator('#book-file').setInputFiles(fixture(name));
      await page.locator('#open-book').click();
      await rejectedWithoutChapter(page);
      expect(requests).toEqual([]);
    });
  }

  test('开书尚在真实archive worker加载时关闭：取消open且可新会话重开', async ({ page, context }) => {
    const requests = await guardNetwork(context);
    // ES2022 project target: Promise.withResolvers is not in its library contract.
    let release!: () => void;
    const gate = new Promise<void>(resolve => { release = resolve; });
    let held = false;
    await context.route('**/engine/src/web-archive-worker.js', async route => {
      if (!held) {
        held = true;
        await gate;
      }
      // Keep the production worker bytes; only scheduling is controlled.
      await route.continue();
    });
    try {
      await openFixture(page, 'm0.epub');
      await expect.poll(() => held, { timeout: 15_000, message: 'Real archive worker request must reach the gate' }).toBe(true);
      expect(page.frames().filter(frame => frame.url().startsWith('blob:'))).toHaveLength(0);
      await page.locator('#close-book').click();
      // This must settle while the worker response is still held, not after a sleep/release.
      await expect(page.locator('#reader-state')).toHaveText('已关闭', { timeout: 10_000 });
      await expect(page.locator('#reader-frame')).toHaveCount(1);
      await expect(page.locator('#build-status [data-key=lock]')).toHaveAttribute('data-value', 'writer-held');
      await expect(page.locator('#open-book')).toBeEnabled();
      expect(page.frames().filter(frame => frame.url().startsWith('blob:'))).toHaveLength(0);
      release();
      await page.locator('#open-book').click();
      const frame = await chapter(page, 'm0.epub');
      await loadedImage(frame, '#local-pixel');
      expect(requests).toEqual([]);
    } finally {
      release();
      await context.unroute('**/engine/src/web-archive-worker.js');
    }
  });
});
