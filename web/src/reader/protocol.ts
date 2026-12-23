import { LIMITS, failure, type Result } from '../security/limits';
import { parseExternalLink } from '../security/url';
export const PROTOCOL_VERSION = 1 as const;
export type Context = { protocol: 1; session: string; generation: number };
export type Rect = { x: number; y: number; width: number; height: number };
export type Location = { cfi: string; fraction: number; chapterTitle: string | null };
export type TocItem = { title: string; href: string; children: TocItem[] };
export type ReaderMark = { id: number; value: string; type: 'highlight' | 'underline' | 'bookmark'; color?: string; note?: string; hasReaderNote?: boolean };
export type SafeStyle = { fontSize: number; lineHeight: number; theme: 'paper' | 'dark'; desktopPageInput: true; allowScript: false };
export type Command =
  | { kind: 'openFile'; file: File; initialCfi: string | null; style: SafeStyle }
  | { kind: 'turn'; direction: -1 | 1; unit: 'page' | 'section' }
  | { kind: 'gotoCfi'; cfi: string } | { kind: 'gotoHref'; href: string }
  | { kind: 'approximateGoto'; fraction: number } | { kind: 'style'; value: SafeStyle }
  | { kind: 'marks'; value: ReaderMark[] } | { kind: 'search'; query: string }
  | { kind: 'cancel'; targetRequestId: string }
  | { kind: 'clearSelection' | 'bookmarkHere' | 'getLocation' | 'close' };
export type Request = Context & { type: 'command'; requestId: string; payload: Command };
export type Reply = Context & { type: 'reply'; requestId: string } & (
  { status: 'accepted' } | { status: 'completed'; location?: Location } | { status: 'rejected'; code: string; message: string }
);
export type ReaderEvent =
  | { kind: 'loadEnd'; direction: 'ltr' | 'rtl' }
  | { kind: 'metadata'; title: string; author: string; cover?: Blob }
  | { kind: 'toc'; items: TocItem[] } | { kind: 'progressChapters'; fractions: number[] }
  | { kind: 'chapterState'; section: number; sections: number; page: number; pages: number }
  | { kind: 'relocated'; location: Location; chapterHref: string | null; readingAction: boolean }
  | { kind: 'selection'; cfi: string; text: string; rect: Rect; annotationIds: number[] }
  | { kind: 'selectionCleared' | 'annotationsWanted' }
  | { kind: 'annotationClick'; id: number; cfi: string; rect: Rect }
  | { kind: 'bookmarkRequest'; remove: boolean; cfi: string; excerpt: string; fraction: number }
  | { kind: 'bookmarkState'; cfi: string | null }
  | { kind: 'searchBatch'; chapter: string; hits: { cfi: string; text: string }[] }
  | { kind: 'searchProgress'; fraction: number } | { kind: 'searchEnd'; cancelled: boolean }
  | { kind: 'tap'; x: number; y: number }
  | { kind: 'shortcut'; action: 'toc' | 'search' | 'style' | 'closePanel' }
  | { kind: 'externalLink'; href: string } | { kind: 'error'; code: string; message: string } | { kind: 'closed' };
export type EventMessage = Context & { type: 'event'; eventId: number; requestId: string | null; payload: ReaderEvent };
export type Bound = Context & { type: 'bound'; buildId: string };
export type PortMessage = Request | Reply | EventMessage | Bound;
export type WindowHandshake = { type: 'reader-ready'; protocol: 1; buildId: string } | (Context & { type: 'reader-init'; buildId: string });
export interface ReaderBridge {
  request(command: Request, signal?: AbortSignal): Promise<Reply>;
  subscribe(listener: (event: EventMessage) => void): () => void;
  destroy(): void;
}

type RecordValue = Record<string, unknown>;
function record(value: unknown): value is RecordValue {
  return typeof value === 'object' && value !== null && !Array.isArray(value) && (Object.getPrototypeOf(value) === Object.prototype || Object.getPrototypeOf(value) === null);
}
function fields(value: unknown, required: string[], optional: string[] = []): value is RecordValue {
  if (!record(value)) return false;
  return required.every(key => Object.hasOwn(value, key)) && Object.keys(value).every(key => required.includes(key) || optional.includes(key));
}
const text = (value: unknown, max: number = LIMITS.text): value is string => typeof value === 'string' && value.length <= max;
const finite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value);
const positiveId = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
const nonnegativeId = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
const fraction = (value: unknown): value is number => finite(value) && value >= 0 && value <= 1;
const uuid = (value: unknown): value is string => typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
const build = (value: unknown): value is string => typeof value === 'string' && /^[0-9a-f]{16}$/.test(value);
function context(value: RecordValue): boolean {
  return value.protocol === PROTOCOL_VERSION && uuid(value.session) && positiveId(value.generation);
}
// Structural-clone data only. Reject accessors without invoking them, symbols,
// exotic prototypes, cycles and excessive work/text before schema traversal.
function withinBudget(value: unknown): boolean {
  let nodes = 0, chars = 0;
  const ancestors = new Set<object>();
  function visit(item: unknown, depth: number): boolean {
    if (++nodes > LIMITS.nodes || depth > 64) return false;
    if (typeof item === 'string') { chars += item.length; return chars <= LIMITS.totalText; }
    if (item === null || typeof item === 'boolean') return true;
    if (typeof item === 'number') return Number.isFinite(item);
    if (typeof item !== 'object') return false;
    if (typeof File !== 'undefined' && item instanceof File) return item.size <= LIMITS.fileBytes && item.name.length <= LIMITS.text;
    if (item instanceof Blob) return item.size <= LIMITS.coverBytes;
    if ((!Array.isArray(item) && !record(item)) || ancestors.has(item)) return false;
    const keys = Reflect.ownKeys(item);
    if (keys.length + nodes > LIMITS.nodes) return false;
    ancestors.add(item);
    for (const key of keys) {
      if (Array.isArray(item) && key === 'length') continue;
      if (typeof key !== 'string') return false;
      if (Array.isArray(item) && !/^(0|[1-9][0-9]*)$/.test(key)) return false;
      const descriptor = Object.getOwnPropertyDescriptor(item, key);
      if (!descriptor || !descriptor.enumerable || !('value' in descriptor) || !visit(descriptor.value, depth + 1)) return false;
    }
    // Sparse arrays are not valid complete protocol lists.
    if (Array.isArray(item) && keys.length !== item.length + 1) return false;
    ancestors.delete(item);
    return true;
  }
  return visit(value, 0);
}
function validRect(value: unknown): boolean {
  return fields(value, ['x', 'y', 'width', 'height']) && finite(value.x) && finite(value.y) && finite(value.width) && value.width >= 0 && finite(value.height) && value.height >= 0;
}
function validLocation(value: unknown): boolean {
  return fields(value, ['cfi', 'fraction', 'chapterTitle']) && text(value.cfi, LIMITS.cfi) && fraction(value.fraction) && (value.chapterTitle === null || text(value.chapterTitle));
}
function validStyle(value: unknown): boolean {
  return fields(value, ['fontSize', 'lineHeight', 'theme', 'desktopPageInput', 'allowScript']) && finite(value.fontSize) && value.fontSize >= 12 && value.fontSize <= 48 && finite(value.lineHeight) && value.lineHeight >= 1 && value.lineHeight <= 3 && (value.theme === 'paper' || value.theme === 'dark') && value.desktopPageInput === true && value.allowScript === false;
}
function validMarks(value: unknown): boolean {
  if (!Array.isArray(value) || value.length > LIMITS.marks) return false;
  const ids = new Set<number>();
  return value.every(mark => {
    if (!fields(mark, ['id', 'value', 'type'], ['color', 'note', 'hasReaderNote']) || !positiveId(mark.id) || ids.has(mark.id) || !text(mark.value, LIMITS.cfi) || typeof mark.type !== 'string' || !['highlight', 'underline', 'bookmark'].includes(mark.type)) return false;
    ids.add(mark.id);
    return (!Object.hasOwn(mark, 'color') || text(mark.color)) && (!Object.hasOwn(mark, 'note') || text(mark.note, LIMITS.note)) && (!Object.hasOwn(mark, 'hasReaderNote') || typeof mark.hasReaderNote === 'boolean');
  });
}
function validToc(value: unknown): boolean {
  let count = 0;
  function list(items: unknown, depth: number): boolean {
    return Array.isArray(items) && (items.length === 0 || depth <= LIMITS.tocDepth) && items.every(item => ++count <= LIMITS.toc && fields(item, ['title', 'href', 'children']) && text(item.title) && text(item.href, LIMITS.cfi) && list(item.children, depth + 1));
  }
  return list(value, 1);
}
function validCommand(value: unknown): boolean {
  if (!record(value)) return false;
  switch (value.kind) {
    case 'openFile': return fields(value, ['kind', 'file', 'initialCfi', 'style']) && typeof File !== 'undefined' && value.file instanceof File && value.file.size <= LIMITS.fileBytes && /\.epub$/i.test(value.file.name) && ['', 'application/epub+zip'].includes(value.file.type) && (value.initialCfi === null || text(value.initialCfi, LIMITS.cfi)) && validStyle(value.style);
    case 'turn': return fields(value, ['kind', 'direction', 'unit']) && (value.direction === -1 || value.direction === 1) && (value.unit === 'page' || value.unit === 'section');
    case 'gotoCfi': return fields(value, ['kind', 'cfi']) && text(value.cfi, LIMITS.cfi);
    case 'gotoHref': return fields(value, ['kind', 'href']) && text(value.href, LIMITS.cfi);
    case 'approximateGoto': return fields(value, ['kind', 'fraction']) && fraction(value.fraction);
    case 'style': return fields(value, ['kind', 'value']) && validStyle(value.value);
    case 'marks': return fields(value, ['kind', 'value']) && validMarks(value.value);
    case 'search': return fields(value, ['kind', 'query']) && text(value.query, LIMITS.search);
    case 'cancel': return fields(value, ['kind', 'targetRequestId']) && uuid(value.targetRequestId);
    case 'clearSelection': case 'bookmarkHere': case 'getLocation': case 'close': return fields(value, ['kind']);
    default: return false;
  }
}
function validEvent(value: unknown): boolean {
  if (!record(value)) return false;
  switch (value.kind) {
    case 'loadEnd': return fields(value, ['kind', 'direction']) && (value.direction === 'ltr' || value.direction === 'rtl');
    case 'metadata': return fields(value, ['kind', 'title', 'author'], ['cover']) && text(value.title) && text(value.author) && (!Object.hasOwn(value, 'cover') || (value.cover instanceof Blob && value.cover.size <= LIMITS.coverBytes && ['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(value.cover.type)));
    case 'toc': return fields(value, ['kind', 'items']) && validToc(value.items);
    case 'progressChapters': return fields(value, ['kind', 'fractions']) && Array.isArray(value.fractions) && value.fractions.length <= LIMITS.toc && value.fractions.every(fraction);
    case 'chapterState': return fields(value, ['kind', 'section', 'sections', 'page', 'pages']) && nonnegativeId(value.section) && nonnegativeId(value.sections) && nonnegativeId(value.page) && nonnegativeId(value.pages);
    case 'relocated': return fields(value, ['kind', 'location', 'chapterHref', 'readingAction']) && validLocation(value.location) && (value.chapterHref === null || text(value.chapterHref, LIMITS.cfi)) && typeof value.readingAction === 'boolean';
    case 'selection': return fields(value, ['kind', 'cfi', 'text', 'rect', 'annotationIds']) && text(value.cfi, LIMITS.cfi) && text(value.text) && validRect(value.rect) && Array.isArray(value.annotationIds) && value.annotationIds.length <= LIMITS.marks && value.annotationIds.every(positiveId) && new Set(value.annotationIds).size === value.annotationIds.length;
    case 'selectionCleared': case 'annotationsWanted': case 'closed': return fields(value, ['kind']);
    case 'annotationClick': return fields(value, ['kind', 'id', 'cfi', 'rect']) && positiveId(value.id) && text(value.cfi, LIMITS.cfi) && validRect(value.rect);
    case 'bookmarkRequest': return fields(value, ['kind', 'remove', 'cfi', 'excerpt', 'fraction']) && typeof value.remove === 'boolean' && text(value.cfi, LIMITS.cfi) && text(value.excerpt) && fraction(value.fraction);
    case 'bookmarkState': return fields(value, ['kind', 'cfi']) && (value.cfi === null || text(value.cfi, LIMITS.cfi));
    case 'searchBatch': return fields(value, ['kind', 'chapter', 'hits']) && text(value.chapter) && Array.isArray(value.hits) && value.hits.length <= LIMITS.searchHits && value.hits.every(hit => fields(hit, ['cfi', 'text']) && text(hit.cfi, LIMITS.cfi) && text(hit.text));
    case 'searchProgress': return fields(value, ['kind', 'fraction']) && fraction(value.fraction);
    case 'searchEnd': return fields(value, ['kind', 'cancelled']) && typeof value.cancelled === 'boolean';
    case 'tap': return fields(value, ['kind', 'x', 'y']) && finite(value.x) && finite(value.y);
    case 'shortcut': return fields(value, ['kind', 'action']) && typeof value.action === 'string' && ['toc', 'search', 'style', 'closePanel'].includes(value.action);
    case 'externalLink': return fields(value, ['kind', 'href']) && text(value.href, LIMITS.cfi) && parseExternalLink(value.href).ok;
    case 'error': return fields(value, ['kind', 'code', 'message']) && text(value.code) && text(value.message);
    default: return false;
  }
}
export function parseWindowHandshake(value: unknown): Result<WindowHandshake> {
  try {
    if (!withinBudget(value) || !record(value) || value.protocol !== PROTOCOL_VERSION || !build(value.buildId)) return failure('INVALID_HANDSHAKE');
    if ((value.type === 'reader-ready' && fields(value, ['type', 'protocol', 'buildId'])) || (value.type === 'reader-init' && fields(value, ['type', 'protocol', 'buildId', 'session', 'generation']) && context(value))) return { ok: true, value: value as WindowHandshake };
    return failure('INVALID_HANDSHAKE');
  } catch { return failure('INVALID_HANDSHAKE'); }
}
export function parsePortMessage(value: unknown): Result<PortMessage> {
  try {
    if (!withinBudget(value) || !record(value) || !context(value)) return failure('INVALID_MESSAGE');
    let valid = false;
    switch (value.type) {
      case 'bound': valid = fields(value, ['type', 'protocol', 'session', 'generation', 'buildId']) && build(value.buildId); break;
      case 'command': valid = fields(value, ['type', 'protocol', 'session', 'generation', 'requestId', 'payload']) && uuid(value.requestId) && validCommand(value.payload); break;
      case 'reply': {
        const keys = ['type', 'protocol', 'session', 'generation', 'requestId', 'status'];
        if (!uuid(value.requestId)) break;
        if (value.status === 'accepted') valid = fields(value, keys);
        if (value.status === 'completed') valid = fields(value, keys, ['location']) && (!Object.hasOwn(value, 'location') || validLocation(value.location));
        if (value.status === 'rejected') valid = fields(value, [...keys, 'code', 'message']) && text(value.code) && text(value.message);
        break;
      }
      case 'event': valid = fields(value, ['type', 'protocol', 'session', 'generation', 'eventId', 'requestId', 'payload']) && positiveId(value.eventId) && (value.requestId === null || uuid(value.requestId)) && validEvent(value.payload); break;
    }
    return valid ? { ok: true, value: value as PortMessage } : failure('INVALID_MESSAGE');
  } catch { return failure('INVALID_MESSAGE'); }
}
// Session/generation equality, buildId equality, event sequence and one-reply
// enforcement require the T02 bridge's current state, not a stateless parser.
