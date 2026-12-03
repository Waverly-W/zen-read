// Zen Read addition (not upstream foliate-js): reading aids for the native host
// (docs/reading-aids.md). Loaded on demand by `ReadingAidsScript.kt` with
// `import(location.origin + '/reader/src/zen-reading-aids.js')`; touches no foliate-js file.
//
// - position(): where the reader is, in foliate-js section bytes, for the "time left" estimate.
// - setFocus(): focus mode. Dims every text block but the current one through a constructed
//   stylesheet adopted by each chapter document, plus one attribute on the current block
//   (attributes do not affect CFIs, so positions and annotations stay valid).

// view.js builds SectionProgress(sections, 1500, 1600): `time` is bytes / 1600.
const BYTES_PER_TIME_UNIT = 1600
const BLOCK = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd,td,th,figcaption,div,section,article,aside'
const CURRENT = 'data-zen-focus-current'
const ACTIVE = 'data-zen-focus'

const view = () => globalThis.reader?.view

/**
 * `{index, sectionBytes, sectionLeft, totalLeft, totalBytes}` for the location on screen, or
 * null for fixed layouts and books without section sizes.
 */
export const position = () => {
  const v = view()
  const loc = v?.lastLocation
  if (!v || v.isFixedLayout || !loc?.time) return null
  const sizes = (v.book?.sections ?? []).map(s => s.linear != 'no' && s.size > 0 ? s.size : 0)
  const index = loc.section?.current
  const totalBytes = sizes.reduce((a, b) => a + b, 0)
  const sectionLeft = loc.time.section * BYTES_PER_TIME_UNIT
  const totalLeft = loc.time.total * BYTES_PER_TIME_UNIT
  if (!Number.isInteger(index) || !(totalBytes > 0) ||
      !Number.isFinite(sectionLeft) || !Number.isFinite(totalLeft)) return null
  return { index, sectionBytes: sizes[index] ?? 0, sectionLeft, totalLeft, totalBytes }
}

const state = {
  enabled: false,
  listening: false,
  dim: 0.35,
  ttsCfi: null,
  current: null,
  frame: 0,
}
const sheets = new WeakMap()
const watched = new WeakSet()

const css = dim => `
html[${ACTIVE}] body :is(${BLOCK}):not(:has(:is(${BLOCK}))) {
  opacity: ${dim};
  transition: opacity 240ms ease;
}
html[${ACTIVE}] body [${CURRENT}],
html[${ACTIVE}] body [${CURRENT}] :is(${BLOCK}) {
  opacity: 1 !important;
}`

const contents = () => (view()?.renderer?.getContents?.() ?? []).filter(c => c.doc?.documentElement)

// Called on every relocate and read-aloud step: the stylesheet (with its costly :has()) is only
// rewritten when it is new or the dim level changed.
const ensureSheet = doc => {
  let entry = sheets.get(doc)
  if (!entry) {
    const Sheet = doc.defaultView?.CSSStyleSheet
    if (!Sheet || !('adoptedStyleSheets' in doc)) return
    entry = { sheet: new Sheet(), dim: null }
    sheets.set(doc, entry)
    doc.adoptedStyleSheets = [...doc.adoptedStyleSheets, entry.sheet]
  }
  if (entry.dim === state.dim) return
  entry.sheet.replaceSync(css(state.dim))
  entry.dim = state.dim
}

// Nearest block element around a node; never the body or the root.
const blockOf = node => {
  const el = node?.nodeType === 1 ? node : node?.parentElement
  const block = el?.closest?.(BLOCK)
  if (!block || block === block.ownerDocument.body) return null
  return block
}

// The leaf block closest to (x, y) in the document's own viewport.
const nearestBlock = (doc, x, y) => {
  let best = null
  let bestDistance = Infinity
  for (const el of doc.body?.querySelectorAll(BLOCK) ?? []) {
    if (el.querySelector(BLOCK)) continue
    const r = el.getBoundingClientRect()
    if (!r.width && !r.height) continue
    const dx = x < r.left ? r.left - x : x > r.right ? x - r.right : 0
    const dy = y < r.top ? r.top - y : y > r.bottom ? y - r.bottom : 0
    const distance = dx * dx + dy * dy
    if (distance < bestDistance) {
      bestDistance = distance
      best = el
      if (distance === 0) break
    }
  }
  return best
}

// Scrolling: the block under the middle of the visible page.
const centerBlock = () => {
  const host = view()?.getBoundingClientRect?.()
  if (!host) return null
  const cx = host.left + host.width / 2
  const cy = host.top + host.height / 2
  for (const { doc } of contents()) {
    const frame = doc.defaultView?.frameElement
    if (!frame) continue
    const r = frame.getBoundingClientRect()
    if (cx < r.left || cx > r.right || cy < r.top || cy > r.bottom) continue
    const x = cx - r.left
    const y = cy - r.top
    return blockOf(doc.elementFromPoint(x, y)) ?? nearestBlock(doc, x, y)
  }
  return null
}

// Read aloud: the block of the passage being spoken, when it is on screen.
const ttsBlock = () => {
  const v = view()
  // Listening started before this module saw a progress event: ask the cursor itself.
  if (!state.ttsCfi) {
    try { state.ttsCfi = v?.tts?.currentDetail?.()?.cfi ?? null } catch (_) { /* no cursor yet */ }
  }
  if (!state.ttsCfi || !v?.resolveNavigation) return null
  try {
    const resolved = v.resolveNavigation(state.ttsCfi)
    const content = contents().find(c => c.index === resolved?.index)
    if (!content) return null
    return blockOf(resolved.anchor(content.doc)?.startContainer)
  } catch (_) {
    return null
  }
}

const apply = block => {
  if (state.current && state.current !== block) state.current.removeAttribute?.(CURRENT)
  state.current = block
  for (const { doc } of contents()) {
    if (block) {
      ensureSheet(doc)
      doc.documentElement.setAttribute(ACTIVE, '')
    } else {
      doc.documentElement.removeAttribute(ACTIVE)
    }
  }
  block?.setAttribute(CURRENT, '')
}

const update = () => {
  state.frame = 0
  const v = view()
  if (!v || !state.enabled || v.isFixedLayout) return apply(null)
  let block = state.listening ? ttsBlock() : null
  // Paginated pages have no "current" paragraph of their own (docs/reading-aids.md §3.1).
  if (!block && !state.listening && v.renderer?.scrolled) block = centerBlock()
  // While listening keep the last spoken block until the next one is on screen.
  if (!block && state.listening && state.current?.isConnected) return
  apply(block)
}

const schedule = () => {
  if (state.frame) return
  state.frame = requestAnimationFrame(update)
}

const watch = v => {
  if (!v || watched.has(v)) return
  watched.add(v)
  v.addEventListener('relocate', schedule)
  v.addEventListener('tts-progress', ({ detail }) => {
    state.ttsCfi = detail?.cfi ?? null
    if (state.enabled && state.listening) schedule()
  })
}

/** Turns focus mode on or off; [listening]: read-aloud is playing this book. */
export const setFocus = ({ enabled, listening, dim } = {}) => {
  state.enabled = enabled === true
  state.listening = listening === true
  if (!state.listening) state.ttsCfi = null
  if (Number.isFinite(dim)) state.dim = Math.max(0.1, Math.min(1, dim))
  watch(view())
  if (state.enabled) schedule()
  else apply(null)
  return true
}
