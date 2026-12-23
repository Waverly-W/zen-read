import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import * as cssAst from 'css-tree';
import { createArchive, validateArchiveEntries, resolveArchivePath } from '../../../reader/engine/src/main/assets/reader/src/web-archive.js';
import { createWebBookPolicy } from '../../../reader/engine/src/main/assets/reader/src/web-book-policy.js';
import { ReaderController } from '../../src/reader/controller';
import { AnnotationMapping, mapSafeStyle, normalizedRectToReader, readerRectToApp } from '../../src/reader/mapping';
import type { Command, Context, EventMessage, Reply, SafeStyle } from '../../src/reader/protocol';
import { createReaderHost, startReaderHost, type WebReader } from '../../reader-host/adapter';
import { LIMITS } from '../../src/security/limits';

const MiB = 1024 * 1024;
const entry = (filename: string, uncompressedSize = 1, compressedSize = uncompressedSize) => ({ filename, uncompressedSize, compressedSize });
describe('Web archive paths and budgets (actual engine modules)', () => {
  it.each(['/OPS/a', '//host/a', '../a', 'OPS/../../a', 'https://host/a', 'blob:opaque', 'data:text/plain,a', 'a?token=x', 'a\\b', 'a\u0000b', 'a%2fb', 'a%5cb', '%2e%2e/a', '%252e%252e/a', 'a%00b'])('rejects archive resource %j', raw => {
    expect(() => resolveArchivePath(raw)).toThrow();
  });
  it('resolves legal parent paths inside the archive, never a network URL', () => {
    expect(resolveArchivePath('../images/图.png', 'OPS/text/one.xhtml')).toBe('OPS/images/图.png');
    expect(resolveArchivePath('two.xhtml#p', 'OPS/text/one.xhtml')).toBe('OPS/text/two.xhtml');
    expect(resolveArchivePath('#p', 'OPS/text/one.xhtml')).toBe('OPS/text/one.xhtml');
  });
  it('accepts a bounded archive and rejects duplicate names', () => {
    expect(() => validateArchiveEntries([entry('mimetype'), entry('OPS/a.xhtml')], 100)).not.toThrow();
    expect(() => validateArchiveEntries([entry('a'), entry('a')], 100)).toThrow();
  });
  it('enforces compressed, expanded, per-entry, count and ratio budgets', () => {
    expect(() => validateArchiveEntries([entry('a')], 100 * MiB + 1)).toThrow();
    expect(() => validateArchiveEntries([entry('a', 20 * MiB + 1)], MiB)).toThrow();
    expect(() => validateArchiveEntries(Array.from({ length: 26 }, (_, i) => entry(`a${i}`, 20 * MiB, Math.ceil(20 * MiB / 100))), 6 * MiB)).toThrow();
    expect(() => validateArchiveEntries(Array.from({ length: 10001 }, (_, i) => entry(`a${i}`)), MiB)).toThrow();
    expect(() => validateArchiveEntries([entry('a', 10100, 100)], 100)).toThrow();
    expect(() => validateArchiveEntries([entry('a', -1)], 100)).toThrow();
    expect(() => validateArchiveEntries([entry('../a')], 100)).toThrow();
  });
  it('accepts the exact per-entry/ratio/count limits instead of blanket rejecting archives', () => {
    expect(validateArchiveEntries([entry('a', 20 * MiB, 20 * MiB)], 100 * MiB).size).toBe(1);
    expect(validateArchiveEntries([entry('a', 10000, 100)], 100).size).toBe(1);
    expect(validateArchiveEntries(Array.from({ length: 10000 }, (_, i) => entry(`a${i}`)), 10000).size).toBe(10000);
  });
  it('rejects pre-abort without a worker, and terminates/rejects an in-flight archive on cancellation', async () => {
    vi.useFakeTimers();
    const file = new File([new Uint8Array([80, 75, 3, 4])], '中文.epub', { type: 'application/epub+zip' });
    const worker = { onmessage: null, onerror: null, postMessage: vi.fn(), terminate: vi.fn() };
    const workerFactory = vi.fn(() => worker);
    const already = new AbortController(); already.abort();
    await expect(createArchive(file, { signal: already.signal, workerFactory })).rejects.toMatchObject({ name: 'AbortError' });
    expect(workerFactory).not.toHaveBeenCalled();
    const abort = new AbortController();
    const opening = createArchive(file, { signal: abort.signal, workerFactory });
    const rejected = expect(opening).rejects.toMatchObject({ name: 'AbortError' });
    await vi.waitFor(() => expect(worker.postMessage).toHaveBeenCalledOnce());
    expect(worker.postMessage.mock.calls[0][0]).toMatchObject({ type: 'open', file });
    abort.abort(); await rejected; expect(worker.terminate).toHaveBeenCalledOnce();
  });
});

describe('CSS AST resource policy', () => {
  const policy = () => createWebBookPolicy({
    archive: { entries: new Map(), has: () => false, get: async () => null },
    cssAst,
  });
  it.each([
    '@import "https://evil.invalid/leak";',
    'p { background: u\\72l(https://evil.invalid/leak) }',
    'p { background: image-set("https://evil.invalid/a" 1x) }',
    'p { --image: url(https://evil.invalid/a); background: var(--image) }',
    'p{--i:"https://evil.invalid/a";background:image-set(var(--i) 1x)}',
    'p{background:image-set(var(--i,"https://evil.invalid/a") 1x)}',
    'p{background:attr(data-url type(<url>))}',
    'p{background:attr(data-url url)}',
    'p { background: url(blob:foreign) }',
    'p { background: url(/ping?secret=x) }',
    'p { background: url(../missing.png) }',
  ])('does not preserve attacker resource in %s', async source => {
    const value = policy();
    try {
      await expect(value.rewriteCSS(source, 'OPS/a.css')).rejects.toBeInstanceOf(Error);
    } finally { value.destroy(); }
  });
  it('preserves legitimate CJK/RTL text layout declarations', async () => {
    const value = policy();
    try {
      const css = await value.rewriteCSS('p{direction:rtl;writing-mode:vertical-rl;line-height:1.8}', 'OPS/a.css');
      expect(css).toContain('direction:rtl');
      expect(css).toContain('writing-mode:vertical-rl');
    } finally { value.destroy(); }
  });
  it('rewrites valid local image and import references through this archive, with declaration-list context', async () => {
    const entries = new Map([
      ['OPS/images/图.png', new Blob([new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10])], { type: 'image/png' })],
      ['OPS/inner.css', new Blob(['p{direction:rtl}'], { type: 'text/css' })],
    ]);
    const value = createWebBookPolicy({ archive: { has: (name: string) => entries.has(name), get: async (name: string) => entries.get(name) ?? null }, cssAst });
    try {
      const result = await value.rewriteCSS('@import "inner.css";p{background:url("images/图.png")}', 'OPS/a.css');
      expect(result).toContain('direction:rtl'); expect(result).toContain('blob:'); expect(result).not.toContain('images/图.png');
      expect(await value.rewriteCSS('color:red;direction:rtl', 'OPS/a.xhtml', 'declarationList')).toContain('direction:rtl');
    } finally { value.destroy(); }
    await expect(value.resolveResource('images/图.png', 'OPS/a.xhtml')).rejects.toThrow(/BOOK_CLOSED/);
  });
  it('validates but preserves relative navigation href, removes xml:base and rejects active schemes', async () => {
    // A minimal DOM boundary fixture; this does not claim real browser sanitization.
    class ElementFixture {
      parentElement: ElementFixture | null = null;
      textContent = '';
      private attrs: Map<string, string>;
      constructor(readonly localName: string, attributes: Record<string, string>) { this.attrs = new Map(Object.entries(attributes)); }
      get attributes() { return [...this.attrs].map(([name, value]) => ({ name, value })); }
      hasAttribute(name: string) { return this.attrs.has(name); }
      getAttribute(name: string) { return this.attrs.get(name) ?? null; }
      setAttribute(name: string, value: string) { this.attrs.set(name, value); }
      removeAttribute(name: string) { this.attrs.delete(name); }
      removeAttributeNode(attr: { name: string }) { this.attrs.delete(attr.name); }
      querySelector() { return null; }
      remove() {}
    }
    const policy = createWebBookPolicy({ archive: { has: (path: string) => ['OPS/notes.xhtml', 'OPS/text/a.xhtml'].includes(path), get: async () => null }, cssAst });
    const relative = new ElementFixture('a', { href: '../notes.xhtml#n', 'xml:base': 'https://evil.invalid/' });
    const external = new ElementFixture('a', { href: 'https://example.org/article' });
    const fragment = new ElementFixture('a', { href: '#local' });
    const root = new ElementFixture('html', { 'xml:base': 'https://evil.invalid/' });
    const document = (nodes: ElementFixture[]) => ({ documentElement: root, head: null, childNodes: [], querySelector: () => null, querySelectorAll: () => [root, ...nodes] });
    try {
      await policy.sanitizeDocument(document([relative, external, fragment]), 'OPS/text/a.xhtml');
      expect(relative.getAttribute('href')).toBe('../notes.xhtml#n'); expect(external.getAttribute('href')).toBe('https://example.org/article');
      expect(fragment.getAttribute('href')).toBe('#local'); expect(relative.hasAttribute('xml:base')).toBe(false); expect(root.hasAttribute('xml:base')).toBe(false);
      await expect(policy.sanitizeDocument(document([new ElementFixture('a', { href: 'javascript:alert(1)' })]), 'OPS/text/a.xhtml')).rejects.toThrow();
    } finally { policy.destroy(); }
  });
  it('resolves external section links without archive navigation or allowing URL credentials', () => {
    const value = createWebBookPolicy({ archive: { has: (path: string) => path === 'OPS/a.xhtml', get: async () => null }, cssAst });
    try {
      expect(value.resolveHref('https://example.org/x', 'OPS/a.xhtml')).toBe('https://example.org/x');
      expect(value.resolveHref('#local', 'OPS/a.xhtml')).toBe('OPS/a.xhtml#local');
      expect(() => value.resolveHref('https://user:password@example.org/x', 'OPS/a.xhtml')).toThrow();
      expect(() => value.resolveHref('javascript:alert(1)', 'OPS/a.xhtml')).toThrow();
      expect(() => value.navigation('https://example.org/x', 'OPS/a.xhtml')).toThrow();
    } finally { value.destroy(); }
  });
  it('keeps same-document SVG fragments local without reading the archive or awaiting its own cache entry', async () => {
    const get = vi.fn(async () => new Blob(['<svg/>'], { type: 'image/svg+xml' }));
    const value = createWebBookPolicy({ archive: { has: (path: string) => path === 'OPS/icons.svg', get }, cssAst });
    try {
      await expect(value.resolveResource('icons.svg#symbol', 'OPS/icons.svg')).resolves.toBe('#symbol');
      expect(get).not.toHaveBeenCalled();
      await expect(value.resolveResource('icons.svg', 'OPS/icons.svg')).rejects.toThrow('RESOURCE_CYCLE');
      expect(get).not.toHaveBeenCalled();
    } finally { value.destroy(); }
  });
  it('routes HTML resource and EPUB chapter parsing through the inert policy parser (source gate, not browser evidence)', () => {
    const source = readFileSync(new URL('../../../reader/engine/src/main/assets/reader/src/web-book-policy.js', import.meta.url), 'utf8');
    const epub = readFileSync(new URL('../../../reader/engine/src/main/assets/reader/src/epub.js', import.meta.url), 'utf8');
    expect(source).toMatch(/async\s+function\s+parseDocument\s*\(/);
    expect(source).toMatch(/createElement\(['"]template['"]\)/);
    expect(source).not.toMatch(/parseFromString\([^;\n]*['"]text\/html['"]/);
    const resourceBranch = source.slice(source.indexOf("if (['image/svg+xml'"), source.indexOf('function navigation'));
    expect(resourceBranch).toMatch(/await\s+parseDocument\s*\(/);
    expect(resourceBranch).not.toContain('new DOMParser');
    const chapterMethod = epub.match(/async loadDocument\(item\)\s*\{([\s\S]*?)\n    \}/)?.[1];
    expect(chapterMethod).toBeDefined();
    expect(chapterMethod).toMatch(/this\.webPolicy\.parseDocument\s*\(/);
    expect(chapterMethod).not.toContain('this.webPolicy.sanitizeDocument');
  });
});

const build = { protocol: 1 as const, buildId: '0123456789abcdef', appOrigin: 'http://localhost:4173', readerOrigin: 'http://localhost:4174' };
const style: SafeStyle = { fontSize: 24, lineHeight: 1.8, theme: 'paper', desktopPageInput: true, allowScript: false };
const session = '123e4567-e89b-42d3-a456-426614174000';
const scope = { workspace: 'workspace', bookHash: 'hash', session, generation: 1 };
const markA = '123e4567-e89b-42d3-a456-426614174001';
const markB = '123e4567-e89b-42d3-a456-426614174002';

describe('mapping: engine units, session IDs and CSS pixels', () => {
  it('uses complete trusted engine defaults, not book-provided capability flags', () => {
    const value = mapSafeStyle(style);
    expect(value).toMatchObject({ fontSize: 1.5, spacing: 1.8, allowScript: false, desktopPageInput: true, customCSSEnabled: false, customCSS: '', codeHighlightTheme: 'off' });
    expect(value.fontName).toBe('book');
    for (const key of ['fontName', 'fontPath', 'englishFontName', 'englishFontPath', 'fontWeight', 'simulateBold', 'letterSpacing', 'textIndent', 'paragraphSpacing', 'fontColor', 'backgroundColor', 'justify', 'textAlign', 'hyphenate', 'writingMode', 'backgroundImage', 'useBookStyles', 'headingFontSize', 'topMargin', 'bottomMargin', 'sideMargin', 'maxColumnCount', 'columnThreshold', 'pageTurnStyle', 'selectionLocale', 'selectionSafeInsets']) {
      expect(value[key as keyof typeof value], key).not.toBeUndefined();
    }
    expect(JSON.stringify(value)).not.toMatch(/undefined|NaN/);
    expect(mapSafeStyle({ ...style, theme: 'dark' }).backgroundColor).not.toBe(value.backgroundColor);
  });
  it('maps an 800x600 normalized range to R viewport CSS px', () => {
    expect(normalizedRectToReader({ left: .1, top: .2, right: .6, bottom: .8 }, { width: 800, height: 600 })).toEqual({ x: 80, y: 120, width: 400, height: 360 });
  });
  it('maps scaled iframe content box, borders and A document scroll without DPR', () => {
    const frame = { getBoundingClientRect: () => ({ left: 20, top: 30, width: 1640, height: 1240 }), offsetWidth: 820, offsetHeight: 620, clientLeft: 10, clientTop: 10, clientWidth: 800, clientHeight: 600 };
    const rect = { x: 80, y: 120, width: 400, height: 360 };
    expect(readerRectToApp(rect, frame)).toEqual({ x: 200, y: 290, width: 800, height: 720 });
    expect(readerRectToApp(rect, frame, { x: 100, y: 250 })).toEqual({ x: 300, y: 540, width: 800, height: 720 });
  });
  it('rejects non-finite coordinates and zero-size frame rather than returning NaN', () => {
    expect(() => normalizedRectToReader({ left: NaN, top: 0, right: 1, bottom: 1 }, { width: 800, height: 600 })).toThrow();
    expect(() => readerRectToApp({ x: 0, y: 0, width: 1, height: 1 }, { getBoundingClientRect: () => ({ left: 0, top: 0, width: 0, height: 0 }), offsetWidth: 0, offsetHeight: 0, clientLeft: 0, clientTop: 0, clientWidth: 0, clientHeight: 0 })).toThrow();
  });
  it('does not reuse removed UUID IDs within a generation; unknown/old/cross-book IDs reject', () => {
    const map = new AnnotationMapping(scope);
    expect(map.allocate(markA, scope)).toBe(1);
    expect(map.allocate(markA, scope)).toBe(1);
    expect(map.uuidFor(1, scope)).toBe(markA);
    map.remove(markA, scope);
    expect(() => map.uuidFor(1, scope)).toThrow();
    expect(map.allocate(markB, scope)).toBe(2);
    expect(map.allocate(markA, scope)).toBe(3);
    expect(() => map.uuidFor(2, { ...scope, generation: 2 })).toThrow();
    expect(() => map.numericFor(markB, { ...scope, bookHash: 'other' })).toThrow();
    map.clear();
    expect(map.allocate(markA, scope)).toBe(4);
    map.destroy();
    expect(() => map.allocate(markB, scope)).toThrow();
  });
  it('projects duplicate CFI values deterministically without mutating UUID records; colors become fixed hex', () => {
    const map = new AnnotationMapping(scope);
    const value = 'epubcfi(/6/2!/4/2,/1:0,/1:10)';
    const a = Object.freeze({ uuid: markA, value, type: 'highlight' as const, color: 'yellow' });
    const b = Object.freeze({ uuid: markB, value, type: 'underline' as const, color: '#f00' });
    const source = Object.freeze([b, a]);
    const projected = map.project(source, scope);
    expect(projected).toEqual([{ id: 1, value, type: 'highlight', color: '#ffff00' }]);
    expect(map.project([a, b], scope)).toEqual(projected); expect(source).toHaveLength(2);
    expect(a.uuid).toBe(markA); expect(b.uuid).toBe(markB);
    expect(map.project([b], scope)[0].id).toBe(2);
    expect(() => map.uuidFor(1, scope)).toThrow();
    expect(() => map.project([{ ...a, color: 'url(https://evil.invalid/ping)' }], scope)).toThrow();
  });
  it('retains notes above 16KiB up to the approved 64KiB note budget', () => {
    const map = new AnnotationMapping(scope);
    const annotation = { uuid: markA, value: 'epubcfi(/6/2)', type: 'highlight' as const, note: 'n'.repeat(64 * 1024) };
    expect(map.project([annotation], scope)[0].note).toBe(annotation.note);
    expect(() => map.project([{ ...annotation, note: 'n'.repeat(64 * 1024 + 1) }], scope)).toThrow();
  });
});

// Only browser IO is substituted. Requests, schema, timers and state are the actual controller.
class TestPort {
  onmessage: ((event: MessageEvent) => void) | null = null;
  onmessageerror: (() => void) | null = null;
  sent: unknown[] = [];
  closed = false;
  postMessage(value: unknown) { this.sent.push(value); }
  start() {}
  close() { this.closed = true; }
  receive(data: unknown) { this.onmessage?.({ data } as MessageEvent); }
}
function harness(beforeClose?: () => Promise<void>) {
  vi.useFakeTimers();
  const host = new EventTarget();
  const port = new TestPort();
  const transferred = new TestPort();
  const postMessage = vi.fn();
  const frameEvents = new EventTarget();
  const remove = vi.fn();
  const source = { postMessage };
  const iframe = Object.assign(frameEvents, { src: `${build.readerOrigin}/index.html`, contentWindow: source, remove });
  let nextId = 10;
  // Expose browser-style numeric IDs over Vitest's fake timer scheduler;
  // lifecycle tests advance time explicitly, never wait on wall-clock delays.
  let nextTimerId = 1;
  const timers = new Map<number, () => void>();
  const clock = {
    setTimeout(callback: () => void, milliseconds: number): number {
      const id = nextTimerId++;
      const handle = globalThis.setTimeout(() => { timers.delete(id); callback(); }, milliseconds);
      timers.set(id, () => globalThis.clearTimeout(handle));
      return id;
    },
    clearTimeout(id: number): void {
      const cancel = timers.get(id);
      if (cancel !== undefined) { cancel(); timers.delete(id); }
    },
  };
  const controller = new ReaderController({
    iframe: iframe as unknown as HTMLIFrameElement, build, beforeClose,
    window: host as unknown as Window,
    clock,
    messageChannelFactory: () => ({ port1: port, port2: transferred }) as unknown as MessageChannel,
    uuid: () => `123e4567-e89b-42d3-a456-${String(nextId++).padStart(12, '0')}`,
  });
  const ready = (overrides: Record<string, unknown> = {}, origin = build.readerOrigin, eventSource: unknown = source) => {
    const event = new Event('message');
    Object.assign(event, { origin, source: eventSource, data: { type: 'reader-ready', protocol: 1, buildId: build.buildId, ...overrides }, ports: [] });
    host.dispatchEvent(event);
  };
  const bound = (overrides: Record<string, unknown> = {}) => port.receive({ ...controller.context, type: 'bound', buildId: build.buildId, ...overrides });
  const reply = (requestId: string, status: 'accepted' | 'completed' = 'completed', overrides: Record<string, unknown> = {}) => port.receive({ ...controller.context, type: 'reply', requestId, status, ...overrides });
  let eventId = 0;
  const event = (payload: EventMessage['payload'], requestId: string | null = null, overrides: Record<string, unknown> = {}) => port.receive({ ...controller.context, type: 'event', eventId: ++eventId, requestId, payload, ...overrides });
  const last = () => port.sent.at(-1) as Context & { requestId: string; payload: Command };
  const start = async () => { const promise = controller.start(); ready(); bound(); await promise; };
  const open = async () => {
    await start();
    const opening = controller.command({ kind: 'openFile', file: new File(['epub'], '中文.epub', { type: 'application/epub+zip' }), initialCfi: null, style });
    const requestId = last().requestId;
    reply(requestId, 'accepted');
    await opening;
    event({ kind: 'loadEnd', direction: 'ltr' }, requestId);
    expect(controller.state).toBe('restoring');
    // An explicit location query acknowledges completion of engine restoration.
    expect(last().payload.kind).toBe('getLocation');
    reply(last().requestId, 'completed', { location: { cfi: 'epubcfi(/6/2)', fraction: 0, chapterTitle: null } });
    await Promise.resolve();
    expect(controller.state).toBe('ready');
  };
  return { controller, host, iframe, port, transferred, source, postMessage, remove, ready, bound, reply, event, last, start, open };
}
afterEach(() => { vi.useRealTimers(); });

describe('A ReaderController handshake and request lifecycle', () => {
  it('requires exact source/origin/build/protocol, one transfer and bound before accepting commands', async () => {
    const h = harness();
    expect(h.controller.state).toBe('idle');
    const started = h.controller.start();
    expect(h.controller.state).toBe('frameLoading');
    h.ready({}, 'https://wrong.invalid'); h.ready({}, build.readerOrigin, {}); h.ready({ protocol: 2 });
    expect(h.postMessage).not.toHaveBeenCalled();
    h.ready(); h.ready();
    expect(h.controller.state).toBe('handshaking');
    expect(h.postMessage).toHaveBeenCalledTimes(1);
    expect(h.postMessage.mock.calls[0]).toEqual([{ ...h.controller.context, type: 'reader-init', buildId: build.buildId }, build.readerOrigin, [h.transferred]]);
    await expect(h.controller.command({ kind: 'getLocation' })).rejects.toThrow();
    h.bound({ generation: h.controller.context.generation + 1 });
    expect(h.controller.state).toBe('handshaking');
    h.bound(); await started;
    expect(h.controller.state).toBe('opening');
    h.bound();
    expect(h.controller.state).toBe('opening');
    h.controller.destroy();
  });
  it('fails VERSION_MISMATCH immediately only for parsed messages from the expected origin and source', async () => {
    const h = harness(); const started = h.controller.start(); const failed = expect(started).rejects.toThrow('VERSION_MISMATCH');
    h.ready({ buildId: 'ffffffffffffffff' }, 'https://wrong.invalid');
    h.ready({ buildId: 'ffffffffffffffff' }, build.readerOrigin, {});
    expect(h.controller.state).toBe('frameLoading');
    h.ready({ buildId: 'ffffffffffffffff' });
    expect(h.controller.state).toBe('failed'); expect(h.postMessage).not.toHaveBeenCalled(); await failed; h.controller.destroy();
  });
  it('requires loadEnd then restoration acknowledgement, and ignores stale generation and duplicate replies', async () => {
    const h = harness(); await h.open();
    const observed: EventMessage[] = []; h.controller.subscribe(value => observed.push(value));
    const pending = h.controller.command({ kind: 'getLocation' }); const requestId = h.last().requestId;
    h.reply(requestId, 'completed', { generation: h.controller.context.generation + 1 });
    h.reply(requestId); await pending;
    h.reply(requestId, 'accepted');
    h.event({ kind: 'tap', x: 1, y: 2 }, null, { generation: h.controller.context.generation + 1 });
    // Old generation must not consume the new generation's event sequence.
    h.port.receive({ ...h.controller.context, type: 'event', eventId: 2, requestId: null, payload: { kind: 'tap', x: 3, y: 4 } });
    expect(observed).toHaveLength(1);
    expect(h.controller.state).toBe('ready');
    h.controller.destroy();
  });
  it('suppresses readingAction during restoration and treats accepted open errors as terminal', async () => {
    const h = harness(); await h.start();
    const observed: EventMessage[] = []; h.controller.subscribe(value => observed.push(value));
    const opening = h.controller.command({ kind: 'openFile', file: new File(['epub'], 'a.epub', { type: 'application/epub+zip' }), initialCfi: 'range', style });
    const id = h.last().requestId; h.reply(id, 'accepted'); await opening;
    h.event({ kind: 'relocated', location: { cfi: 'point', fraction: .25, chapterTitle: null }, chapterHref: 'one.xhtml', readingAction: true }, id);
    expect(observed[0].payload).toMatchObject({ kind: 'relocated', readingAction: false });
    h.event({ kind: 'error', code: 'INVALID_RESTORE_CFI', message: 'restore failed' }, id);
    expect(h.controller.state).toBe('failed'); expect(h.remove).not.toHaveBeenCalled();
    h.controller.destroy();
  });
  it('rejects duplicate outgoing request IDs and event gaps/replays', async () => {
    const h = harness(); await h.open();
    const request = { ...h.controller.context, type: 'command' as const, requestId: markA, payload: { kind: 'getLocation' as const } };
    const first = h.controller.request(request); h.reply(markA); await first;
    await expect(h.controller.request(request)).rejects.toThrow();
    const observed = vi.fn(); h.controller.subscribe(observed);
    h.port.receive({ ...h.controller.context, type: 'event', eventId: 1, requestId: null, payload: { kind: 'tap', x: 1, y: 1 } });
    expect(observed).not.toHaveBeenCalled();
    h.port.receive({ ...h.controller.context, type: 'event', eventId: 3, requestId: null, payload: { kind: 'tap', x: 1, y: 1 } });
    expect(observed).not.toHaveBeenCalled();
    expect(h.controller.state).toBe('failed');
    h.controller.destroy();
  });
  it('searchProgress=1 is not searchEnd; late batches after real end/cancel are discarded', async () => {
    const h = harness(); await h.open();
    const observed: EventMessage[] = []; h.controller.subscribe(value => observed.push(value));
    const search = h.controller.command({ kind: 'search', query: '书' }); const id = h.last().requestId;
    h.reply(id, 'accepted'); await search;
    h.event({ kind: 'searchProgress', fraction: 1 }, id);
    h.event({ kind: 'searchBatch', chapter: '章', hits: [{ cfi: 'range', text: '书' }] }, id);
    h.event({ kind: 'searchEnd', cancelled: false }, id);
    h.event({ kind: 'searchBatch', chapter: 'late', hits: [] }, id);
    expect(observed.map(value => value.payload.kind)).toEqual(['searchProgress', 'searchBatch', 'searchEnd']);
    const abort = new AbortController();
    const second = h.controller.command({ kind: 'search', query: 'a' }, abort.signal); const secondId = h.last().requestId;
    h.reply(secondId, 'accepted'); await second;
    abort.abort();
    expect(h.last().payload).toEqual({ kind: 'cancel', targetRequestId: secondId });
    h.reply(h.last().requestId);
    h.event({ kind: 'searchBatch', chapter: 'cancelled', hits: [] }, secondId);
    expect(observed).toHaveLength(3);
    h.controller.destroy();
  });
  it('applies 30s handshake, 30s open including accepted phase, and ordinary 10s budgets', async () => {
    vi.useFakeTimers();
    const h = harness(); const started = h.controller.start(); const failed = expect(started).rejects.toThrow(/TIMEOUT/);
    await vi.advanceTimersByTimeAsync(29999); expect(h.controller.state).toBe('frameLoading');
    await vi.advanceTimersByTimeAsync(1); await failed;
    expect(h.controller.state).toBe('failed'); h.controller.destroy();
    const o = harness(); await o.start();
    const opening = o.controller.command({ kind: 'openFile', file: new File(['epub'], 'a.epub', { type: 'application/epub+zip' }), initialCfi: null, style });
    o.reply(o.last().requestId, 'accepted'); await opening;
    await vi.advanceTimersByTimeAsync(29999); expect(o.controller.state).toBe('opening');
    await vi.advanceTimersByTimeAsync(1); expect(o.controller.state).toBe('failed'); o.controller.destroy();
    const c = harness(); await c.open();
    const pending = c.controller.command({ kind: 'getLocation' }); const timeout = expect(pending).rejects.toThrow(/TIMEOUT/);
    await vi.advanceTimersByTimeAsync(10000); await timeout; c.controller.destroy();
  });
  it('resets search idle budget only for actual search progress and terminates on errors', async () => {
    vi.useFakeTimers(); const h = harness(); await h.open();
    const search = h.controller.command({ kind: 'search', query: '书' }); const id = h.last().requestId;
    h.reply(id, 'accepted'); await search;
    await vi.advanceTimersByTimeAsync(9000);
    h.event({ kind: 'searchBatch', chapter: 'one', hits: [{ cfi: 'range', text: '书' }] }, id);
    await vi.advanceTimersByTimeAsync(9000); expect(h.controller.state).toBe('ready');
    h.event({ kind: 'error', code: 'SEARCH_FAILED', message: 'failed' }, id);
    const listener = vi.fn(); h.controller.subscribe(listener);
    h.event({ kind: 'searchEnd', cancelled: false }, id);
    expect(listener).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(10000); expect(h.controller.state).toBe('ready');
    const idle = h.controller.command({ kind: 'search', query: 'idle' }); const idleId = h.last().requestId; h.reply(idleId, 'accepted'); await idle;
    h.event({ kind: 'searchProgress', fraction: .5 }, idleId);
    await vi.advanceTimersByTimeAsync(9000); h.event({ kind: 'searchProgress', fraction: .5 }, idleId);
    await vi.advanceTimersByTimeAsync(1000); expect(h.controller.state).toBe('failed'); h.controller.destroy();
  });
  it('freezes new work during beforeClose and does not destroy A when saving fails; retry succeeds', async () => {
    let rejectSave: (reason: Error) => void = () => {};
    const save = vi.fn<() => Promise<void>>().mockImplementationOnce(() => new Promise((_resolve, reject) => { rejectSave = reject; })).mockResolvedValueOnce(undefined);
    const h = harness(save); await h.open(); const original = h.controller.context;
    const closing = h.controller.close(); const failed = expect(closing).rejects.toThrow('IDB failed');
    await expect(h.controller.command({ kind: 'turn', direction: 1, unit: 'page' })).rejects.toThrow();
    rejectSave(new Error('IDB failed')); await failed;
    expect(h.controller.state).toBe('ready'); expect(h.port.closed).toBe(false); expect(h.remove).not.toHaveBeenCalled();
    expect(h.controller.context).toEqual(original);
    const retry = h.controller.close(); await Promise.resolve();
    expect(h.last().payload.kind).toBe('close'); h.reply(h.last().requestId); await retry;
    expect(h.controller.state).toBe('closed'); expect(h.port.closed).toBe(true); expect(h.remove).toHaveBeenCalledOnce();
    expect(h.controller.context.generation).toBe(original.generation + 1);
  });
  it('close retires accepted open locally and sends only close, not an opening cancel', async () => {
    const h = harness(); await h.start();
    const opening = h.controller.command({ kind: 'openFile', file: new File(['epub'], 'held.epub', { type: 'application/epub+zip' }), initialCfi: null, style });
    const openId = h.last().requestId; h.reply(openId, 'accepted'); await opening;
    const offset = h.port.sent.length;
    const closing = h.controller.close(); await Promise.resolve();
    expect(h.controller.state).toBe('closing');
    expect(h.port.sent.slice(offset)).toEqual([expect.objectContaining({ payload: { kind: 'close' } })]);
    h.event({ kind: 'error', code: 'CANCELLED', message: 'Reader closing' }, openId);
    expect(h.controller.state).toBe('closing'); expect(h.port.closed).toBe(false);
    h.reply(h.last().requestId); await closing;
    expect(h.controller.state).toBe('closed'); expect(h.remove).toHaveBeenCalledOnce();
  });
  it('close retires accepted search locally without sending an independent cancel', async () => {
    const h = harness(); await h.open();
    const searching = h.controller.command({ kind: 'search', query: 'held' });
    h.reply(h.last().requestId, 'accepted'); await searching;
    const offset = h.port.sent.length;
    const closing = h.controller.close(); await Promise.resolve();
    expect(h.port.sent.slice(offset)).toEqual([expect.objectContaining({ payload: { kind: 'close' } })]);
    h.reply(h.last().requestId); await closing;
  });
  it('destroys timed-out R only after successful A save; rejects timeout rather than claiming saved', async () => {
    vi.useFakeTimers(); const save = vi.fn().mockResolvedValue(undefined); const h = harness(save); await h.open();
    const closing = h.controller.close(); const timeout = expect(closing).rejects.toThrow(/TIMEOUT/);
    await vi.advanceTimersByTimeAsync(10000); await timeout;
    expect(save).toHaveBeenCalledOnce(); expect(h.controller.state).toBe('closed'); expect(h.port.closed).toBe(true);
  });
  it('retries even a synchronously thrown beforeClose failure, and raw close cannot bypass the gate', async () => {
    const save = vi.fn<() => Promise<void>>().mockImplementationOnce(() => { throw new Error('SYNC_IDB_FAILED'); }).mockResolvedValueOnce(undefined);
    const h = harness(save); await h.open();
    await expect(h.controller.command({ kind: 'close' })).rejects.toThrow('SYNC_IDB_FAILED');
    expect(h.controller.state).toBe('ready'); expect(h.port.closed).toBe(false);
    const closed = h.controller.command({ kind: 'close' }); await Promise.resolve();
    expect(h.last().payload.kind).toBe('close'); const id = h.last().requestId; h.reply(id);
    expect(await closed).toMatchObject({ type: 'reply', requestId: id, status: 'completed' });
    expect(save).toHaveBeenCalledTimes(2); expect(h.controller.state).toBe('closed');
  });
  it('continues opening and restoration while a deferred close save fails, without replaying consumed events', async () => {
    let rejectSave: (error: Error) => void = () => {};
    const h = harness(() => new Promise<void>((_resolve, reject) => { rejectSave = reject; }));
    await h.start();
    const opening = h.controller.command({ kind: 'openFile', file: new File(['epub'], 'a.epub'), initialCfi: null, style });
    const id = h.last().requestId; h.reply(id, 'accepted'); await opening;
    const closing = h.controller.close(); const failed = expect(closing).rejects.toThrow('SAVE_FAILED');
    expect(h.controller.state).toBe('opening');
    await expect(h.controller.command({ kind: 'style', value: style })).rejects.toThrow('READER_CLOSING');
    h.event({ kind: 'loadEnd', direction: 'ltr' }, id);
    expect(h.controller.state).toBe('restoring'); expect(h.last().payload.kind).toBe('getLocation');
    h.reply(h.last().requestId, 'completed', { location: { cfi: 'epubcfi(/6/2)', fraction: 0, chapterTitle: null } });
    await Promise.resolve(); expect(h.controller.state).toBe('ready');
    rejectSave(new Error('SAVE_FAILED')); await failed;
    expect(h.controller.state).toBe('ready'); expect(h.port.closed).toBe(false); expect(h.remove).not.toHaveBeenCalled();
    const next = h.controller.command({ kind: 'getLocation' }); h.reply(h.last().requestId); await next;
    await vi.advanceTimersByTimeAsync(30000); expect(h.controller.state).toBe('ready'); h.controller.destroy();
  });
  it('keeps a restoration reply or real reader failure reached during deferred save instead of restoring stale state', async () => {
    let rejectSave: (error: Error) => void = () => {};
    const h = harness(() => new Promise<void>((_resolve, reject) => { rejectSave = reject; }));
    await h.start();
    const opening = h.controller.command({ kind: 'openFile', file: new File(['epub'], 'a.epub'), initialCfi: null, style });
    const id = h.last().requestId; h.reply(id, 'accepted'); await opening;
    h.event({ kind: 'loadEnd', direction: 'ltr' }, id);
    const restore = h.last().requestId;
    const closing = h.controller.close(); const failed = expect(closing).rejects.toThrow('SAVE_FAILED');
    h.reply(restore, 'completed', { location: { cfi: 'epubcfi(/6/2)', fraction: 0, chapterTitle: null } });
    await Promise.resolve(); expect(h.controller.state).toBe('ready');
    h.event({ kind: 'error', code: 'CHAPTER_FAILED', message: 'failed' });
    expect(h.controller.state).toBe('failed');
    rejectSave(new Error('SAVE_FAILED')); await failed;
    expect(h.controller.state).toBe('failed'); expect(h.remove).not.toHaveBeenCalled(); h.controller.destroy();
  });
});

describe('R adapter entry routing', () => {
  const makeWindow = (topLevel: boolean, status: { textContent: string; innerHTML: string }) => {
    const win = { document: { getElementById: vi.fn(() => status) } } as unknown as Window;
    Object.defineProperty(win, 'parent', { value: topLevel ? win : {}, configurable: true });
    return win;
  };

  it('boots offline preparation once at top level without creating a reader host', async () => {
    const bootPreparation = vi.fn(async () => {});
    const createHost = vi.fn(() => { throw new Error('reader host must not be created'); }) as unknown as typeof createReaderHost;
    const status = { textContent: '', innerHTML: 'untouched' };

    expect(startReaderHost({ window: makeWindow(true, status), build, bootPreparation, createHost })).toBeNull();
    await Promise.resolve();
    expect(bootPreparation).toHaveBeenCalledOnce();
    expect(createHost).not.toHaveBeenCalled();
  });

  it('shows preparation failure as text content, without assigning HTML', async () => {
    const bootPreparation = vi.fn(async () => { throw new Error('offline preparation failed'); });
    const status = { textContent: '', innerHTML: 'untouched' };

    startReaderHost({ window: makeWindow(true, status), build, bootPreparation });
    await vi.waitFor(() => expect(status.textContent).not.toBe(''));
    expect(status.innerHTML).toBe('untouched');
  });

  it('keeps iframe startup on the existing reader-host handshake path', () => {
    const bootPreparation = vi.fn(async () => {});
    const host = { start: vi.fn() } as { start: () => void };
    const createHost = vi.fn(() => host) as unknown as typeof createReaderHost;
    const status = { textContent: '', innerHTML: 'untouched' };

    expect(startReaderHost({ window: makeWindow(false, status), build, bootPreparation, createHost })).toBe(host);
    expect(createHost).toHaveBeenCalledWith(expect.objectContaining({ build, window: expect.anything(), onState: expect.any(Function) }));
    expect(host.start).toHaveBeenCalledOnce();
    expect(bootPreparation).not.toHaveBeenCalled();
  });
});

function hostHarness() {
  vi.useFakeTimers();
  const parent = { postMessage: vi.fn() };
  const win = Object.assign(new EventTarget(), {
    parent, location: { origin: build.readerOrigin }, innerWidth: 800, innerHeight: 600,
    setTimeout: (callback: () => void, ms: number) => globalThis.setTimeout(callback, ms),
  });
  const port = new TestPort();
  let bridge: (name: string, value?: unknown) => Promise<unknown> = async () => { throw new Error('ENGINE_NOT_LOADED'); };
  let emitSearch: Parameters<WebReader['search']>[1]['onEvent'] = () => {};
  let finishSearch: () => void = () => {};
  const location = { cfi: 'epubcfi(/6/2!/4/2:0)', fraction: .25, chapterTitle: '章' };
  const engine: WebReader = {
    openFile: vi.fn(async () => {
      await bridge('onMetadata', { title: '书', author: '作者' });
      await bridge('onLoadEnd', { dir: 'ltr' });
    }),
    turn: vi.fn(), gotoCfi: vi.fn(), gotoHref: vi.fn(), approximateGoto: vi.fn(), setStyle: vi.fn(), replaceMarks: vi.fn(), clearSelection: vi.fn(), close: vi.fn(),
    bookmarkHere: vi.fn(() => ({ cfi: 'epubcfi(/6/2!/4,/2,/6)', excerpt: '这一页', fraction: .25 })),
    getLocation: vi.fn(() => location),
    search: vi.fn(async (_query, options) => {
      emitSearch = options.onEvent;
      await new Promise<void>(resolve => { finishSearch = resolve; });
    }),
  };
  const loadEngine = vi.fn(async (selected: typeof bridge) => { bridge = selected; return engine; });
  const host = createReaderHost({ window: win as unknown as Window, build, loadEngine });
  const context: Context = { protocol: 1, session, generation: 1 };
  const init = (ports: TestPort[] = [port], overrides: Record<string, unknown> = {}, origin = build.appOrigin, source: unknown = parent) => {
    const event = new Event('message');
    Object.assign(event, { origin, source, ports, data: { ...context, type: 'reader-init', buildId: build.buildId, ...overrides } });
    win.dispatchEvent(event);
  };
  let counter = 100;
  const send = (payload: Command, overrides: Record<string, unknown> = {}) => {
    const requestId = `123e4567-e89b-42d3-a456-${String(counter++).padStart(12, '0')}`;
    const request = { ...context, type: 'command', requestId, payload, ...overrides };
    port.receive(request);
    return request;
  };
  const messages = () => port.sent as Array<Reply | EventMessage>;
  const open = async () => {
    host.start(); init();
    const file = new File(['epub'], '中文.EPUB', { type: 'application/epub+zip' });
    const request = send({ kind: 'openFile', file, initialCfi: null, style });
    await vi.waitFor(() => expect(host.getState()).toBe('ready'));
    return { request, file };
  };
  return { host, parent, win, port, engine, loadEngine, context, init, send, messages, open, bridge: (name: string, value?: unknown) => bridge(name, value), emitSearch: (event: Parameters<typeof emitSearch>[0]) => emitSearch(event), finishSearch: () => finishSearch() };
}

describe('R actual host: handshake, allowlist, engine events and search iterator completion', () => {
  it('requires exact origin/source/version/build and exactly one port, binds once', () => {
    const h = hostHarness(); h.host.start();
    expect(h.parent.postMessage).toHaveBeenCalledWith({ type: 'reader-ready', protocol: 1, buildId: build.buildId }, build.appOrigin);
    h.init([new TestPort()], {}, 'https://wrong.invalid'); h.init([new TestPort()], {}, build.appOrigin, {});
    h.init([new TestPort()], { protocol: 2 }); h.init([]);
    const one = new TestPort(), two = new TestPort(); h.init([one, two]);
    expect(one.closed).toBe(true); expect(two.closed).toBe(true); expect(h.port.sent).toHaveLength(0);
    h.init(); expect(h.port.sent).toEqual([{ ...h.context, type: 'bound', buildId: build.buildId }]);
    const duplicate = new TestPort(); h.init([duplicate]); expect(duplicate.closed).toBe(true);
    expect(h.port.sent).toHaveLength(1); expect(h.loadEngine).not.toHaveBeenCalled(); h.host.destroy();
  });
  it('fails a trusted init build mismatch immediately and closes every received port', () => {
    const h = hostHarness(); h.host.start();
    h.init([new TestPort()], { buildId: 'ffffffffffffffff' }, 'https://wrong.invalid');
    h.init([new TestPort()], { buildId: 'ffffffffffffffff' }, build.appOrigin, {});
    expect(h.host.getState()).toBe('handshaking');
    const port = new TestPort(); h.init([port], { buildId: 'ffffffffffffffff' });
    expect(h.host.getState()).toBe('failed'); expect(port.closed).toBe(true); expect(port.sent).toHaveLength(0); h.host.destroy();
  });
  it('preserves the File, emits loadEnd after real open, and never executes/replies twice or uses old generation', async () => {
    const h = hostHarness(); const { request, file } = await h.open();
    expect(h.engine.openFile).toHaveBeenCalledWith(file, expect.objectContaining({ initialCfi: null, style, signal: expect.any(AbortSignal) }));
    expect(file.name).toBe('中文.EPUB'); expect(file.type).toBe('application/epub+zip');
    h.port.receive(request);
    expect(h.engine.openFile).toHaveBeenCalledTimes(1);
    expect(h.messages().filter(message => message.type === 'reply' && message.requestId === request.requestId)).toHaveLength(1);
    expect(h.messages().filter(message => message.type === 'event' && message.requestId === request.requestId).map(message => (message as EventMessage).payload.kind)).toEqual(['metadata', 'loadEnd']);
    h.send({ kind: 'turn', direction: 1, unit: 'page' }, { generation: 2 });
    expect(h.engine.turn).not.toHaveBeenCalled();
    const bookmark = h.send({ kind: 'bookmarkHere' });
    await vi.waitFor(() => expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', requestId: bookmark.requestId, payload: { kind: 'bookmarkRequest', remove: false, cfi: 'epubcfi(/6/2!/4,/2,/6)', excerpt: '这一页', fraction: .25 } })));
    expect(h.messages().filter(message => message.requestId === bookmark.requestId).map(message => message.type)).toEqual(['reply', 'event']);
    // The pull-down gesture asks A the same way, without a command.
    await h.bridge('handleBookmark', { remove: true, detail: { cfi: 'epubcfi(/6/2!/4,/2,/6)', content: null, percentage: 2 } });
    expect(h.messages().at(-1)).toMatchObject({ type: 'event', requestId: null, payload: { kind: 'bookmarkRequest', remove: true, excerpt: '', fraction: 1 } });
    const selection = (text: string) => h.bridge('onSelectionEnd', { cfi: 'epubcfi(/6/2!/4,/2,/6)', text, pos: { left: 0, top: 0, right: .5, bottom: .5 }, annotationIds: [] });
    const count = h.messages().length;
    await selection(' \n'); expect(h.messages()).toHaveLength(count);
    await selection('字'.repeat(20_000));
    const long = (h.messages().at(-1) as EventMessage).payload;
    expect(long.kind === 'selection' && [long.text.length, long.text.at(-1), long.cfi]).toEqual([16_384, '…', 'epubcfi(/6/2!/4,/2,/6)']);
    await expect(h.bridge('callArbitraryFunction')).rejects.toThrow();
    expect(await h.bridge('onPdfReadingSettings')).toBeNull();
    expect(await h.bridge('onReaderTap', { x: .5, y: .5 })).toBe(true);
    h.host.destroy();
  });
  it('converts R selection rectangles once, preserves range CFI and rejects footnote selection', async () => {
    const h = hostHarness(); await h.open();
    const range = 'epubcfi(/6/2!/4/2,/1:0,/1:10)';
    await h.bridge('onSelectionEnd', { cfi: range, text: '正文', annotationIds: [1], pos: { left: .1, top: .2, right: .6, bottom: .8 } });
    const selections = h.messages().filter((message): message is EventMessage => message.type === 'event' && message.payload.kind === 'selection');
    expect(selections).toHaveLength(1);
    expect(selections[0].payload).toMatchObject({ cfi: range, annotationIds: [1], rect: { x: 80, y: 120, width: 400 } });
    if (selections[0].payload.kind === 'selection') expect(selections[0].payload.rect.height).toBeCloseTo(360);
    await h.bridge('onSelectionEnd', { footnote: true, cfi: range, text: '脚注', annotationIds: [], pos: { left: 0, top: 0, right: 1, bottom: 1 } });
    expect(h.messages().filter(message => message.type === 'event' && message.payload.kind === 'selection')).toHaveLength(1);
    h.host.destroy();
  });
  it('progress=1 still permits a final batch; only real search resolution emits a single searchEnd', async () => {
    const h = hostHarness(); await h.open();
    const search = h.send({ kind: 'search', query: '书' });
    h.emitSearch({ kind: 'searchProgress', fraction: 1 });
    h.emitSearch({ kind: 'searchBatch', chapter: '最后章', hits: [{ cfi: 'range', text: '书' }] });
    const events = () => h.messages().filter((message): message is EventMessage => message.type === 'event' && message.requestId === search.requestId);
    expect(events().map(message => message.payload.kind)).toEqual(['searchProgress', 'searchBatch']);
    h.finishSearch();
    await vi.waitFor(() => expect(events().map(message => message.payload.kind)).toEqual(['searchProgress', 'searchBatch', 'searchEnd']));
    expect(events().at(-1)?.payload).toEqual({ kind: 'searchEnd', cancelled: false });
    const ids = h.messages().filter((message): message is EventMessage => message.type === 'event').map(message => message.eventId);
    expect(ids).toEqual(ids.map((_id, index) => index + 1)); h.host.destroy();
  });
  it('cancels a search once, drops a non-cooperative old iterator and rejects unknown methods', async () => {
    const h = hostHarness(); await h.open();
    const search = h.send({ kind: 'search', query: 'old' });
    const cancel = h.send({ kind: 'cancel', targetRequestId: search.requestId });
    h.emitSearch({ kind: 'searchBatch', chapter: 'late', hits: [] }); h.finishSearch();
    await Promise.resolve(); await Promise.resolve();
    const events = h.messages().filter((message): message is EventMessage => message.type === 'event' && message.requestId === search.requestId);
    expect(events.map(message => message.payload)).toEqual([{ kind: 'searchEnd', cancelled: true }]);
    expect(h.messages().filter(message => message.type === 'reply' && message.requestId === cancel.requestId)).toHaveLength(1);
    const unknownId = '123e4567-e89b-42d3-a456-426614174099';
    const invalid = { ...h.context, type: 'command', requestId: unknownId, payload: { kind: 'eval', code: 'window.fetch()' } };
    h.port.receive(invalid); h.port.receive(invalid);
    expect(h.messages().filter(message => message.type === 'reply' && message.requestId === unknownId)).toEqual([expect.objectContaining({ status: 'rejected', code: 'INVALID_COMMAND' })]);
    h.host.destroy();
  });
  it('does not emit loadEnd until the real open promise resolves, and preserves restore failure code', async () => {
    const h = hostHarness(); let finishOpen: () => void = () => {};
    vi.mocked(h.engine.openFile).mockImplementationOnce(async () => {
      await h.bridge('onLoadEnd', { dir: 'rtl' });
      await new Promise<void>(resolve => { finishOpen = resolve; });
    });
    const opening = h.open();
    await vi.waitFor(() => expect(h.engine.openFile).toHaveBeenCalledOnce());
    expect(h.host.getState()).toBe('opening');
    expect(h.messages().filter(message => message.type === 'event' && message.payload.kind === 'loadEnd')).toHaveLength(0);
    finishOpen(); await opening;
    expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', payload: { kind: 'loadEnd', direction: 'rtl' } })); h.host.destroy();
    const failed = hostHarness();
    vi.mocked(failed.engine.openFile).mockRejectedValueOnce(new Error('INITIAL_CFI_UNAVAILABLE'));
    failed.host.start(); failed.init();
    const request = failed.send({ kind: 'openFile', file: new File(['epub'], 'a.epub', { type: 'application/epub+zip' }), initialCfi: 'bad', style });
    await vi.waitFor(() => expect(failed.host.getState()).toBe('failed'));
    expect(failed.messages()).toContainEqual(expect.objectContaining({ type: 'event', requestId: request.requestId, payload: expect.objectContaining({ kind: 'error', code: 'INITIAL_CFI_UNAVAILABLE' }) }));
    expect(failed.messages().filter(message => message.type === 'event' && message.payload.kind === 'loadEnd')).toHaveLength(0); failed.host.destroy();
  });
  it('maps progress chapters and onPullUp and suppresses style-caused readingAction', async () => {
    const h = hostHarness(); await h.open();
    await h.bridge('onSetProgressChapters', [{ number: 0, title: '一', start: 0, end: .5 }, { number: 1, title: '二', start: .5, end: 1 }]);
    await h.bridge('onPullUp');
    expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', payload: { kind: 'progressChapters', fractions: [0, .5] } }));
    expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', payload: { kind: 'shortcut', action: 'closePanel' } }));
    vi.mocked(h.engine.setStyle).mockImplementationOnce(async () => {
      await h.bridge('onRelocated', { readingAction: true, currentChapter: 0, totalChapters: 2, chapterCurrentPage: 1, chapterTotalPages: 3 });
    });
    const request = h.send({ kind: 'style', value: style });
    await vi.waitFor(() => expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'reply', requestId: request.requestId, status: 'completed' })));
    expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', payload: expect.objectContaining({ kind: 'relocated', readingAction: false, location: expect.objectContaining({ cfi: 'epubcfi(/6/2!/4/2:0)' }) }) }));
    h.host.destroy();
  });
  it('reports the current TOC link and keeps headings that have none', async () => {
    const h = hostHarness(); await h.open();
    const place = { readingAction: true, currentChapter: 1, totalChapters: 2, chapterCurrentPage: 1, chapterTotalPages: 3 };
    await h.bridge('onSetToc', [{ label: '上篇', subitems: [{ label: '开复解读', href: 'one.xhtml#note' }] }]);
    await h.bridge('onRelocated', { ...place, chapterHref: 'one.xhtml#note' });
    await h.bridge('onRelocated', place);
    expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', payload: { kind: 'toc', items: [{ title: '上篇', href: '', children: [{ title: '开复解读', href: 'one.xhtml#note', children: [] }] }] } }));
    const hrefs = h.messages().flatMap(message => message.type === 'event' && message.payload.kind === 'relocated' ? [message.payload.chapterHref] : []);
    expect(hrefs.slice(-2)).toEqual(['one.xhtml#note', null]);
    h.host.destroy();
  });
  it('repeated search progress cannot keep an idle iterator alive', async () => {
    const h = hostHarness(); await h.open(); const search = h.send({ kind: 'search', query: 'idle' });
    h.emitSearch({ kind: 'searchProgress', fraction: .5 });
    await vi.advanceTimersByTimeAsync(9000); h.emitSearch({ kind: 'searchProgress', fraction: .5 });
    await vi.advanceTimersByTimeAsync(1000);
    await vi.waitFor(() => expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'event', requestId: search.requestId, payload: { kind: 'searchEnd', cancelled: true } })));
    h.host.destroy();
  });
  it('waits for an in-flight import and real engine.close before acknowledging close', async () => {
    const h = hostHarness(); let finishImport: (engine: WebReader) => void = () => {}; let finishClose: () => void = () => {};
    h.loadEngine.mockImplementationOnce(() => new Promise<WebReader>(resolve => { finishImport = resolve; }));
    vi.mocked(h.engine.close).mockImplementationOnce(() => new Promise<void>(resolve => { finishClose = resolve; }));
    h.host.start(); h.init();
    h.send({ kind: 'openFile', file: new File(['epub'], 'a.epub', { type: 'application/epub+zip' }), initialCfi: null, style });
    const close = h.send({ kind: 'close' });
    const replies = () => h.messages().filter(message => message.type === 'reply' && message.requestId === close.requestId);
    expect(replies()).toHaveLength(0);
    finishImport(h.engine); await vi.waitFor(() => expect(h.engine.close).toHaveBeenCalled());
    expect(replies()).toHaveLength(0);
    finishClose(); await vi.waitFor(() => expect(replies()).toEqual([expect.objectContaining({ status: 'completed' })]));
    h.host.destroy();
  });
  it('close while engine.openFile is held enters closing before abort and awaits engine.close', async () => {
    const h = hostHarness(); let openSignal: AbortSignal | undefined; let releaseClose: () => void = () => {};
    vi.mocked(h.engine.openFile).mockImplementationOnce(async (_file, options) => {
      openSignal = options.signal;
      await new Promise<void>((_resolve, reject) => options.signal.addEventListener('abort', () => reject(new DOMException('Cancelled', 'AbortError')), { once: true }));
    });
    vi.mocked(h.engine.close).mockImplementationOnce(() => new Promise<void>(resolve => { releaseClose = resolve; }));
    h.host.start(); h.init();
    h.send({ kind: 'openFile', file: new File(['epub'], 'held.epub', { type: 'application/epub+zip' }), initialCfi: null, style });
    await vi.waitFor(() => expect(h.engine.openFile).toHaveBeenCalledOnce());
    const close = h.send({ kind: 'close' });
    await vi.waitFor(() => expect(h.engine.close).toHaveBeenCalledOnce());
    expect(openSignal?.aborted).toBe(true); expect(h.host.getState()).toBe('closing');
    expect(h.port.closed).toBe(false);
    expect(h.messages().filter(message => message.type === 'reply' && message.requestId === close.requestId)).toHaveLength(0);
    releaseClose();
    await vi.waitFor(() => expect(h.messages()).toContainEqual(expect.objectContaining({ type: 'reply', requestId: close.requestId, status: 'completed' })));
    expect(h.host.getState()).toBe('closed'); h.host.destroy();
  });
  it('does not issue closed or completed when engine resource release fails', async () => {
    const h = hostHarness(); await h.open(); vi.mocked(h.engine.close).mockRejectedValueOnce(new Error('release failed'));
    const request = h.send({ kind: 'close' }); await vi.waitFor(() => expect(h.host.getState()).toBe('failed'));
    expect(h.messages().filter(message => message.type === 'reply' && message.requestId === request.requestId)).toEqual([expect.objectContaining({ status: 'rejected' })]);
    expect(h.messages().filter(message => message.type === 'event' && message.payload.kind === 'closed')).toHaveLength(0); h.host.destroy();
  });
});

describe('bounded session request history without eviction or replay', () => {
  it('A counts unique accepted requests only, retains old IDs and fails before admitting request 10001', async () => {
    const h = harness(); await h.open();
    let first: Context & { type: 'command'; requestId: string; payload: Command } | undefined;
    // openFile and its automatic restoration getLocation already consumed two IDs.
    for (let count = 2; count < LIMITS.maxSessionRequests; count++) {
      const pending = h.controller.command({ kind: 'getLocation' });
      const request = { ...h.last(), type: 'command' as const };
      first ??= request;
      h.reply(request.requestId); await pending;
      if (count === 2 || count === LIMITS.maxSessionRequests - 1) {
        await expect(h.controller.request(first)).rejects.toThrow('DUPLICATE_READER_REQUEST');
        h.reply(first.requestId); // duplicate replies never consume more history
      }
    }
    const sent = h.port.sent.length;
    await expect(h.controller.command({ kind: 'getLocation' })).rejects.toThrow('SESSION_LIMIT');
    expect(h.controller.state).toBe('failed'); expect(h.port.closed).toBe(true);
    expect(h.port.sent).toHaveLength(sent);
    await expect(h.controller.request(first!)).rejects.toThrow();
    expect(h.port.sent).toHaveLength(sent); h.controller.destroy();
  });
  it('rechecks A budget after superseding search sends its nested cancel as request 10000', async () => {
    const h = harness(); await h.open();
    const search = h.controller.command({ kind: 'search', query: 'old' });
    const oldSearch = { ...h.last(), type: 'command' as const };
    h.reply(oldSearch.requestId, 'accepted'); await search;
    // open + restore + active search consume three IDs. Stop at 9999.
    for (let count = 3; count < LIMITS.maxSessionRequests - 1; count++) {
      const pending = h.controller.command({ kind: 'getLocation' });
      h.reply(h.last().requestId); await pending;
    }
    await expect(h.controller.request(oldSearch)).rejects.toThrow('DUPLICATE_READER_REQUEST');
    const before = h.port.sent.length;
    expect(before).toBe(LIMITS.maxSessionRequests - 1);
    await expect(h.controller.command({ kind: 'search', query: 'new' })).rejects.toThrow('SESSION_LIMIT');
    expect(h.port.sent).toHaveLength(LIMITS.maxSessionRequests);
    expect(h.last().payload).toEqual({ kind: 'cancel', targetRequestId: oldSearch.requestId });
    expect(h.controller.state).toBe('failed'); expect(h.port.closed).toBe(true);
    await expect(h.controller.request(oldSearch)).rejects.toThrow('DUPLICATE_READER_REQUEST');
    expect(h.port.sent).toHaveLength(LIMITS.maxSessionRequests); h.controller.destroy();
  });
  it('R budgets invalid-payload envelopes too, ignores duplicates and emits one bounded failure before closing', () => {
    const h = hostHarness(); h.host.start(); h.init();
    let first: object | undefined;
    for (let count = 0; count < LIMITS.maxSessionRequests; count++) {
      const request = h.send({ kind: 'bookmarkHere' }, count % 2 ? { payload: { kind: 'unknown' } } : {});
      first ??= request;
      if (count === 0 || count === LIMITS.maxSessionRequests - 1) h.port.receive(first);
    }
    expect(h.messages().filter(message => message.type === 'reply')).toHaveLength(LIMITS.maxSessionRequests);
    h.send({ kind: 'bookmarkHere' }, { payload: { kind: 'unknown' } });
    expect(h.host.getState()).toBe('failed'); expect(h.port.closed).toBe(true);
    const after = h.port.sent.length;
    h.port.receive(first); h.send({ kind: 'bookmarkHere' });
    expect(h.port.sent).toHaveLength(after);
    expect(h.messages().filter(message => message.type === 'event' && message.payload.kind === 'error' && message.payload.code === 'SESSION_LIMIT')).toHaveLength(1);
    expect(h.messages().filter(message => message.type === 'reply')).toHaveLength(LIMITS.maxSessionRequests);
    expect(h.loadEngine).not.toHaveBeenCalled(); h.host.destroy();
  });
});
