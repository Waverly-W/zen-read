import type { ReaderMark, Rect } from './protocol';
import { LIMITS } from '../security/limits';

// Pure engine module: one trusted default table, no book/DOM/vendor import.
export { mapWebStyle as mapSafeStyle, mapWebStyle as mapEngineStyle } from '../../../reader/engine/src/main/assets/reader/src/web-host.js';

export type MappingScope = Readonly<{
  workspace: string;
  bookHash: string;
  session: string;
  generation: number;
}>;

const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
export type ReaderAnnotation = Omit<ReaderMark, 'id'> & { uuid: string };
const namedColors: Readonly<Record<string, string>> = Object.freeze({
  yellow: '#ffff00', red: '#ff0000', green: '#008000', blue: '#0000ff',
  orange: '#ffa500', purple: '#800080', pink: '#ffc0cb', black: '#000000',
  white: '#ffffff', gray: '#808080', grey: '#808080', transparent: '#00000000',
});

/** A-only identity table. Never persist numeric IDs or infer identity from CFI. */
export class AnnotationMapping {
  readonly scope: MappingScope;
  private readonly byUUID = new Map<string, number>();
  private readonly byNumber = new Map<number, string>();
  private next = 1;
  private destroyed = false;

  constructor(scope: MappingScope) {
    if (!scope.workspace || !scope.bookHash || !uuidPattern.test(scope.session) || !Number.isSafeInteger(scope.generation) || scope.generation <= 0) throw new Error('INVALID_MAPPING_SCOPE');
    this.scope = Object.freeze({ ...scope });
  }

  private assertScope(scope: MappingScope): void {
    if (this.destroyed) throw new Error('MAPPING_DESTROYED');
    if (scope.workspace !== this.scope.workspace || scope.bookHash !== this.scope.bookHash || scope.session !== this.scope.session || scope.generation !== this.scope.generation) throw new Error('STALE_MAPPING_SCOPE');
  }

  allocate(uuid: string, scope: MappingScope): number {
    this.assertScope(scope);
    if (!uuidPattern.test(uuid)) throw new Error('INVALID_ANNOTATION_UUID');
    const existing = this.byUUID.get(uuid);
    if (existing !== undefined) return existing;
    if (!Number.isSafeInteger(this.next)) throw new Error('MAPPING_ID_EXHAUSTED');
    const id = this.next++;
    this.byUUID.set(uuid, id);
    this.byNumber.set(id, uuid);
    return id;
  }

  numericFor(uuid: string, scope: MappingScope): number {
    this.assertScope(scope);
    const id = this.byUUID.get(uuid);
    if (id === undefined) throw new Error('UNKNOWN_ANNOTATION_UUID');
    return id;
  }

  uuidFor(id: number, scope: MappingScope): string {
    this.assertScope(scope);
    if (!Number.isSafeInteger(id) || id <= 0) throw new Error('INVALID_ANNOTATION_ID');
    const uuid = this.byNumber.get(id);
    if (uuid === undefined) throw new Error('UNKNOWN_ANNOTATION_ID');
    return uuid;
  }

  remove(uuid: string, scope: MappingScope): void {
    this.assertScope(scope);
    const id = this.byUUID.get(uuid);
    if (id === undefined) return;
    this.byUUID.delete(uuid);
    this.byNumber.delete(id);
  }
  /**
   * The engine indexes marks by range value, so render one deterministic UUID
   * per exact CFI. This is a readonly display projection, never dedup tombstones.
   * Removed/hidden numeric IDs become invalid; reappearance gets a new ID.
   */
  project(annotations: readonly ReaderAnnotation[], scope: MappingScope): ReaderMark[] {
    this.assertScope(scope);
    if (annotations.length > Math.min(LIMITS.marks, 10000)) throw new Error('ANNOTATION_LIMIT');
    const uuids = new Set<string>();
    const normalized = annotations.map(annotation => {
      if (!uuidPattern.test(annotation.uuid) || uuids.has(annotation.uuid) || !annotation.value.startsWith('epubcfi(') || annotation.value.length > LIMITS.cfi || !['highlight', 'underline', 'bookmark'].includes(annotation.type)) throw new Error('INVALID_ANNOTATION');
      uuids.add(annotation.uuid);
      let color = annotation.color;
      if (color !== undefined) {
        color = namedColors[color.toLowerCase()] ?? color.toLowerCase();
        if (!/^#(?:[a-f0-9]{3}|[a-f0-9]{6}|[a-f0-9]{8})$/.test(color)) throw new Error('UNSAFE_ANNOTATION_COLOR');
      }
      if (annotation.note !== undefined && annotation.note.length > LIMITS.note) throw new Error('ANNOTATION_NOTE_LIMIT');
      return { ...annotation, color };
    }).sort((a, b) => a.uuid < b.uuid ? -1 : a.uuid > b.uuid ? 1 : 0);
    const values = new Set<string>();
    const visible = normalized.filter(annotation => {
      if (values.has(annotation.value)) return false;
      values.add(annotation.value);
      return true;
    });
    const visibleUUIDs = new Set(visible.map(annotation => annotation.uuid));
    for (const uuid of this.byUUID.keys()) if (!visibleUUIDs.has(uuid)) this.remove(uuid, scope);
    return visible.map(annotation => ({
      id: this.allocate(annotation.uuid, scope), value: annotation.value, type: annotation.type,
      ...(annotation.color === undefined ? {} : { color: annotation.color }),
      ...(annotation.note === undefined ? {} : { note: annotation.note }),
      ...(annotation.hasReaderNote === undefined ? {} : { hasReaderNote: annotation.hasReaderNote }),
    }));
  }


  /** Clear a repaint projection, but never rewind this generation's allocator. */
  clear(): void {
    this.byUUID.clear();
    this.byNumber.clear();
  }

  destroy(): void {
    this.clear();
    this.destroyed = true;
  }
}

export type NormalizedRect = { left: number; top: number; right: number; bottom: number };
export type Viewport = { width: number; height: number };

/** Engine normalized coordinates → R viewport CSS px. Not device pixels. */
export function normalizedRectToReader(rect: NormalizedRect, viewport: Viewport): Rect {
  const values = [rect.left, rect.top, rect.right, rect.bottom, viewport.width, viewport.height];
  if (!values.every(Number.isFinite) || viewport.width <= 0 || viewport.height <= 0 || rect.left < 0 || rect.top < 0 || rect.right > 1 || rect.bottom > 1 || rect.left > rect.right || rect.top > rect.bottom) throw new Error('INVALID_NORMALIZED_RECT');
  const x = rect.left * viewport.width;
  const y = rect.top * viewport.height;
  return { x, y, width: rect.right * viewport.width - x, height: rect.bottom * viewport.height - y };
}

export type IframeGeometry = Pick<HTMLIFrameElement, 'offsetWidth' | 'offsetHeight' | 'clientLeft' | 'clientTop' | 'clientWidth' | 'clientHeight'> & {
  getBoundingClientRect(): Pick<DOMRect, 'left' | 'top' | 'width' | 'height'>;
};

/**
 * R viewport CSS px → A viewport CSS px. Supply A scroll for document coordinates.
 * Supports axis-aligned positive CSS scaling (including ancestor scaling), not rotation.
 * iframe borders scale with the border box; R coordinates start inside those borders.
 */
export function readerRectToApp(rect: Rect, iframe: IframeGeometry, scroll: { x: number; y: number } = { x: 0, y: 0 }): Rect {
  const box = iframe.getBoundingClientRect();
  const values = [rect.x, rect.y, rect.width, rect.height, box.left, box.top, box.width, box.height, iframe.offsetWidth, iframe.offsetHeight, iframe.clientLeft, iframe.clientTop, iframe.clientWidth, iframe.clientHeight, scroll.x, scroll.y];
  if (!values.every(Number.isFinite) || rect.width < 0 || rect.height < 0 || box.width <= 0 || box.height <= 0 || iframe.offsetWidth <= 0 || iframe.offsetHeight <= 0 || iframe.clientWidth <= 0 || iframe.clientHeight <= 0) throw new Error('INVALID_IFRAME_RECT');
  const scaleX = box.width / iframe.offsetWidth;
  const scaleY = box.height / iframe.offsetHeight;
  return {
    x: box.left + (iframe.clientLeft + rect.x) * scaleX + scroll.x,
    y: box.top + (iframe.clientTop + rect.y) * scaleY + scroll.y,
    width: rect.width * scaleX,
    height: rect.height * scaleY,
  };
}
