import { describe, expect, it } from 'vitest';
import { parseWindowHandshake, parsePortMessage } from '../../src/reader/protocol';
import { parsePublicOrigins, isExpectedWindowEvent } from '../../src/security/origins';
import { normalizeAccountInput, resolveDavPath, parseExternalLink } from '../../src/security/url';
import { LIMITS } from '../../src/security/limits';

const session = '123e4567-e89b-42d3-a456-426614174000';
const requestId = '123e4567-e89b-42d3-a456-426614174001';
const context = { protocol: 1, session, generation: 1 };
const buildId = '0123456789abcdef';
const location = { cfi: 'epubcfi(/6/2)', fraction: 0.5, chapterTitle: null };
const rect = { x: 2, y: -2, width: 1, height: 3 };
const style = { fontSize: 18, lineHeight: 1.5, theme: 'paper', desktopPageInput: true, allowScript: false };
const command = (payload: unknown) => ({ ...context, type: 'command', requestId, payload });
const event = (payload: unknown) => ({ ...context, type: 'event', eventId: 1, requestId: null, payload });
const file = () => new File(['epub'], '中文.EPUB', { type: 'application/epub+zip' });
const commands: unknown[] = [
  { kind: 'openFile', file: file(), initialCfi: null, style },
  { kind: 'turn', direction: -1, unit: 'page' }, { kind: 'turn', direction: 1, unit: 'section' },
  { kind: 'gotoCfi', cfi: 'cfi' }, { kind: 'gotoHref', href: 'chapter.xhtml' },
  { kind: 'approximateGoto', fraction: 0 }, { kind: 'style', value: style },
  { kind: 'marks', value: [{ id: 1, value: 'range', type: 'highlight', color: 'yellow', note: 'note', hasReaderNote: true }, { id: 2, value: 'range', type: 'underline' }, { id: 3, value: 'point', type: 'bookmark' }] },
  { kind: 'search', query: '书' }, { kind: 'cancel', targetRequestId: requestId },
  ...['clearSelection', 'bookmarkHere', 'getLocation', 'close'].map(kind => ({ kind })),
];
const events: unknown[] = [
  { kind: 'loadEnd', direction: 'ltr' }, { kind: 'loadEnd', direction: 'rtl' },
  { kind: 'metadata', title: 'book', author: 'author', cover: new Blob(['x'], { type: 'image/png' }) },
  { kind: 'toc', items: [{ title: 'one', href: 'one.xhtml', children: [] }] },
  { kind: 'progressChapters', fractions: [0, 0.5, 1] },
  { kind: 'chapterState', section: 0, sections: 1, page: 0, pages: 1 },
  { kind: 'relocated', location, chapterHref: 'one.xhtml', readingAction: true }, { kind: 'relocated', location, chapterHref: null, readingAction: false },
  { kind: 'selection', cfi: 'range', text: 'text', rect, annotationIds: [1, 2] },
  { kind: 'selectionCleared' }, { kind: 'annotationsWanted' },
  { kind: 'annotationClick', id: 1, cfi: 'range', rect },
  { kind: 'bookmarkRequest', remove: false, cfi: 'point', excerpt: 'text', fraction: 1 },
  { kind: 'bookmarkState', cfi: null }, { kind: 'bookmarkState', cfi: 'point' },
  { kind: 'searchBatch', chapter: 'one', hits: [{ cfi: 'point', text: 'text' }] },
  { kind: 'searchProgress', fraction: 1 }, { kind: 'searchEnd', cancelled: false },
  { kind: 'tap', x: -1, y: 5 },
  ...['toc', 'search', 'style', 'closePanel'].map(action => ({ kind: 'shortcut', action })),
  { kind: 'externalLink', href: 'https://example.org/' },
  { kind: 'error', code: 'UNSUPPORTED', message: 'unsupported' }, { kind: 'closed' },
];

describe('完整协议 union（纯 parser 不冒充端口状态机）', () => {
  it.each(commands)('允许命令 %#', payload => expect(parsePortMessage(command(payload)).ok).toBe(true));
  it.each(events)('允许事件 %#', payload => expect(parsePortMessage(event(payload)).ok).toBe(true));
  it('所有命令及事件拒绝额外键，非空请求关联保持可解析', () => {
    for (const payload of commands) {
      if (typeof payload === 'object' && payload !== null) expect(parsePortMessage(command({ ...payload, unexpected: true })).ok).toBe(false);
    }
    for (const payload of events) {
      if (typeof payload === 'object' && payload !== null) expect(parsePortMessage(event({ ...payload, unexpected: true })).ok).toBe(false);
      expect(parsePortMessage({ ...event(payload), requestId }).ok).toBe(true);
    }
  });
  it.each([{ status: 'accepted' }, { status: 'completed' }, { status: 'completed', location }, { status: 'rejected', code: 'NO', message: 'no' }])('允许回执 %#', reply => {
    expect(parsePortMessage({ ...context, type: 'reply', requestId, ...reply }).ok).toBe(true);
  });
  it('握手与 bound 不丢构建绑定', () => {
    for (const value of [{ type: 'reader-ready', protocol: 1, buildId }, { type: 'reader-init', ...context, buildId }]) expect(parseWindowHandshake(value).ok).toBe(true);
    expect(parsePortMessage({ type: 'bound', ...context, buildId }).ok).toBe(true);
  });
  it.each([null, {}, [], { type: 'reader-ready', protocol: 2, buildId }, { type: 'reader-ready', protocol: 1, buildId: 'bad' }, { type: 'reader-ready', protocol: 1, buildId, secret: true }, { type: 'reader-init', ...context, buildId, generation: 0 }])('拒绝非法握手 %#', value => expect(parseWindowHandshake(value).ok).toBe(false));
  it.each([
    { ...command({ kind: 'eval', script: 'x' }) },
    { ...command({ kind: 'fetch', url: 'https://example.org' }) },
    { ...command({ kind: 'close', extra: true }) },
    { ...command({ kind: 'style', value: { ...style, allowScript: true } }) },
    { ...command({ kind: 'style', value: { ...style, desktopPageInput: false } }) },
    { ...command({ kind: 'style', value: { ...style, fontSize: 49 } }) },
    { ...command({ kind: 'style', value: { ...style, lineHeight: 0 } }) },
    { ...command({ kind: 'style', value: { ...style, theme: 'evil' } }) },
    ...[NaN, Infinity, -1, 1.01].map(fraction => command({ kind: 'approximateGoto', fraction })),
    ...[0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1].map(generation => ({ ...command({ kind: 'close' }), generation })),
    { ...command({ kind: 'close' }), session: 'not-uuid' },
    { ...command({ kind: 'close' }), requestId: '' },
    { ...command({ kind: 'close' }), protocol: 2 },
    { ...command({ kind: 'close' }), password: 'not allowed' },
    event({ kind: 'selection', cfi: 'x', text: '', rect: { ...rect, width: -1 }, annotationIds: [] }),
    event({ kind: 'tap', x: Infinity, y: 0 }),
    { ...event({ kind: 'closed' }), eventId: 0 },
    event({ kind: 'annotationsWanted', arbitrary: true }),
    command({ kind: 'marks', value: [{ id: 1, value: 'x', type: ['bookmark'] }] }),
    event({ kind: 'shortcut', action: ['toc'] }),
    command({ kind: 'marks', value: [{ id: 1, value: 'x', type: 'bookmark' }, { id: 1, value: 'y', type: 'bookmark' }] }),
    event({ kind: 'selection', cfi: 'x', text: '', rect, annotationIds: [1, 1] }),
    event({ kind: 'externalLink', href: 'javascript:alert(1)' }),
    { ...context, type: 'reply', requestId, status: 'accepted', location },
    { ...context, type: 'bound', buildId: 'wrong' },
  ])('拒绝非法载荷 %#', value => expect(parsePortMessage(value).ok).toBe(false));
  it('拒绝继承属性、访问器、循环及总节点超额', () => {
    expect(parsePortMessage(Object.create(command({ kind: 'close' }))).ok).toBe(false);
    const getter = Object.defineProperty(command({ kind: 'close' }), 'requestId', { get() { throw Error('must not execute'); } });
    expect(parsePortMessage(getter).ok).toBe(false);
    const cyclic: Record<string, unknown> = {}; cyclic.self = cyclic;
    expect(parsePortMessage(cyclic).ok).toBe(false);
    expect(parsePortMessage(event({ kind: 'progressChapters', fractions: Array(LIMITS.nodes + 1).fill(0) })).ok).toBe(false);
  });
  it('拒绝 File 类型/名称/MIME/字节超限及 cover 不安全类型', () => {
    for (const value of [new Blob(['x']), new File(['x'], 'x.zip'), new File(['x'], 'x.epub', { type: 'text/html' }), new File([new Uint8Array(LIMITS.fileBytes + 1)], 'x.epub')]) {
      expect(parsePortMessage(command({ kind: 'openFile', file: value, initialCfi: null, style })).ok).toBe(false);
    }
    expect(parsePortMessage(command({ kind: 'openFile', file: new File(['x'], 'x.epub'), initialCfi: 'cfi', style })).ok).toBe(true);
    for (const cover of [new Blob(['x'], { type: 'image/svg+xml' }), new Blob([new Uint8Array(LIMITS.coverBytes + 1)], { type: 'image/png' })]) expect(parsePortMessage(event({ kind: 'metadata', title: '', author: '', cover })).ok).toBe(false);
  });
  it('逐项及累计预算不静默截断', () => {
    for (const payload of [
      { kind: 'search', query: 'x'.repeat(513) }, { kind: 'gotoCfi', cfi: 'x'.repeat(16385) },
      { kind: 'marks', value: [{ id: 1, value: 'x', type: 'bookmark', note: 'x'.repeat(65537) }] },
      { kind: 'marks', value: Array.from({ length: 10001 }, (_, n) => ({ id: n + 1, value: 'x', type: 'bookmark' })) },
    ]) expect(parsePortMessage(command(payload)).ok).toBe(false);
    expect(parsePortMessage(event({ kind: 'searchBatch', chapter: '', hits: Array.from({ length: 101 }, () => ({ cfi: '', text: '' })) })).ok).toBe(false);
    const note = 'x'.repeat(65536);
    expect(parsePortMessage(command({ kind: 'marks', value: Array.from({ length: 17 }, (_, n) => ({ id: n + 1, value: '', type: 'bookmark', note })) })).ok).toBe(false);
    let items = [{ title: '', href: '', children: [] as unknown[] }];
    for (let i = 0; i < 16; i++) items = [{ title: '', href: '', children: items }];
    expect(parsePortMessage(event({ kind: 'toc', items })).ok).toBe(false);
    expect(parsePortMessage(event({ kind: 'toc', items: Array.from({ length: 10001 }, () => ({ title: '', href: '', children: [] })) })).ok).toBe(false);
  });
});

const account = (baseURL = 'https://EXAMPLE.org:443/dav', folder = '书 架/One', username = ' User ') => normalizeAccountInput({ baseURL, folder, username });
describe('canonical DAV identity 与段级解析', () => {
  it('host/默认端口/尾斜杠等价，保留编码与用户名', () => {
    expect(account()).toEqual(account('https://example.org/dav/'));
    const result = account('https://example.org/%c3%a9/');
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.value.canonicalBaseURL).toBe('https://example.org/%C3%A9/');
      expect(result.value.identityTuple).toBe(JSON.stringify(['https://example.org/%C3%A9/', '%E4%B9%A6%20%E6%9E%B6/One', ' User ']));
      expect(resolveDavPath(result.value, ['books', 'a b.epub'])).toEqual({ ok: true, value: 'https://example.org/%C3%A9/%E4%B9%A6%20%E6%9E%B6/One/books/a%20b.epub' });
      for (const segments of [['..'], ['a/b'], ['%2e'], ['https://evil.org'], [''], ['a\\b'], ['.'], ['a?x'], ['a#x']]) expect(resolveDavPath(result.value, segments).ok).toBe(false);
    }
  });
  it('大小写 path/username 及 folder 不合并', () => {
    expect(account()).not.toEqual(account('https://example.org/DAV'));
    expect(account()).not.toEqual(account(undefined, undefined, ' user '));
    expect(account()).not.toEqual(account(undefined, 'other'));
  });
  it.each(['https://example.org/%FF/', 'https://example.org/%C0%AE/', 'https://example.org/%E0%A4/'])('拒绝无效UTF8百分号序列 %s', base => expect(account(base).ok).toBe(false));
  it.each(['http://example.org/', 'https://user@example.org/', 'https://example.org/?', 'https://example.org/#', 'https://example.org/?x=1', 'https://example.org/#x', 'https://example.org/../', 'https://example.org/./', 'https://example.org/%2e%2e/', 'https://example.org/%252e/', 'https://example.org/%2f/', 'https://example.org/%5c/', 'https://example.org/%zz/', 'https://example.org//x', 'https://example.org/\\x', ' https://example.org/', 'https://example.org/\n', 'https://example.org/%00/'])('拒绝原始危险根 %s', base => expect(account(base).ok).toBe(false));
  it.each(['/x', 'x/', 'a//b', '..', '.', '%2e', 'a\\b', 'a?x', 'a#x', 'a\u0000'])('拒绝 folder %s', folder => expect(account(undefined, folder).ok).toBe(false));
  it('用户名和输入长度边界', () => {
    expect(account(undefined, '', '').ok).toBe(false);
    expect(account(undefined, '', 'x\n').ok).toBe(false);
    expect(account(undefined, '', 'x'.repeat(257)).ok).toBe(false);
    expect(account(undefined, 'x'.repeat(1025)).ok).toBe(false);
    expect(account('https://example.org/' + 'x'.repeat(4096)).ok).toBe(false);
  });
});

describe('公开双源/来源与外链', () => {
  it('默认只使用固定 localhost 双源，正式显式 HTTPS 且异源', () => {
    expect(parsePublicOrigins({ mode: 'development' }).ok).toBe(true);
    expect(parsePublicOrigins({ mode: 'production' }).ok).toBe(false);
    expect(parsePublicOrigins({ mode: 'production', appOrigin: 'https://a.example', readerOrigin: 'https://r.example' }).ok).toBe(true);
    for (const input of [
      { mode: 'production', appOrigin: 'https://a.example', readerOrigin: 'https://a.example' },
      { mode: 'production', appOrigin: 'http://localhost:4173', readerOrigin: 'http://localhost:4174' },
      { mode: 'development', appOrigin: 'http://127.0.0.1:4173', readerOrigin: 'http://localhost:4174' },
      { mode: 'development', appOrigin: 'https://a.example', readerOrigin: 'https://r.example' },
      { mode: 'production', appOrigin: 'https://a.example/', readerOrigin: 'https://r.example' },
      { mode: 'production', appOrigin: 'https://user@a.example', readerOrigin: 'https://r.example' },
    ]) expect(parsePublicOrigins(input).ok).toBe(false);
  });
  it('origin/source 必须同时严格匹配', () => {
    const source = {};
    expect(isExpectedWindowEvent({ origin: 'https://r.example', source }, 'https://r.example', source)).toBe(true);
    expect(isExpectedWindowEvent({ origin: 'https://evil.example', source }, 'https://r.example', source)).toBe(false);
    expect(isExpectedWindowEvent({ origin: 'https://r.example', source: {} }, 'https://r.example', source)).toBe(false);
    expect(isExpectedWindowEvent({ origin: 'https://r.example', source: null }, 'https://r.example', null)).toBe(false);
  });
  it.each(['https://example.org/a', 'http://example.org/a'])('允许绝对外链 %s', value => expect(parseExternalLink(value).ok).toBe(true));
  it.each(['//example.org', '/path', 'javascript:x', 'data:text/html,x', 'file:///x', 'https://u:p@example.org/', 'https://example.org/\n', ' https://example.org', 'https://example.org/\\x'])('拒绝外链 %s', value => expect(parseExternalLink(value).ok).toBe(false));
});
