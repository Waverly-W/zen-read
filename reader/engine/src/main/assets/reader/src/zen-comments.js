// Zen Read addition (not upstream foliate-js): comment bubbles for AI reader comments
// (docs/ai-comments.md §12). Loaded on demand by `CommentsScript.kt` with
// `import(location.origin + '/reader/src/zen-comments.js')`; touches no foliate-js file.
//
// A commented paragraph gets one attribute holding its count; a constructed stylesheet draws the
// count as an `::after` bubble. Attributes and pseudo-elements add no text nodes, so CFIs,
// annotations, search and read-aloud offsets stay valid. Taps on a bubble are caught in the
// capture phase (before page turning and link handling) and reported to the host as
// `onZenComments({cfi})`.

const COUNT = 'data-zen-cmt'
const HOT = 'data-zen-cmt-hot'
const BLOCK = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd,td,th,figcaption,div,section,article,aside'

const view = () => globalThis.reader?.view

// section index → [{cfi, count, hot}]
const wanted = new Map()
let visible = true
const marked = new WeakMap() // doc → Set of elements carrying the attribute
const prepared = new WeakSet()
const watched = new WeakSet()

// A speech-bubble chip (one sharp corner, like a tail) in a warm accent. The accent is mixed with
// the page's text colour, so it darkens on light pages and lightens on dark ones and keeps its
// contrast under every reader theme. Hot paragraphs get a stronger fill and an outline.
const ACCENT = '#e8742a'
const css = `
[${COUNT}]::after {
  content: attr(${COUNT});
  display: inline-block;
  margin-inline-start: 0.4em;
  padding: 0.05em 0.6em;
  min-width: 1.2em;
  font: 700 0.72em/1.5 system-ui, sans-serif;
  font-style: normal;
  letter-spacing: 0;
  text-indent: 0;
  text-align: center;
  vertical-align: 0.25em;
  border-radius: 0.85em 0.85em 0.85em 0.2em;
  background: rgba(232, 116, 42, 0.2);
  color: #c85a16;
  background: color-mix(in srgb, ${ACCENT} 21%, transparent);
  color: color-mix(in srgb, ${ACCENT} 70%, currentColor);
  -webkit-user-select: none;
  user-select: none;
}
[${HOT}]::after {
  background: rgba(232, 116, 42, 0.3);
  box-shadow: inset 0 0 0 1px rgba(232, 116, 42, 0.7);
  background: color-mix(in srgb, ${ACCENT} 34%, transparent);
  box-shadow: inset 0 0 0 1px color-mix(in srgb, ${ACCENT} 75%, currentColor);
  color: color-mix(in srgb, ${ACCENT} 62%, currentColor);
}`

const contents = () => (view()?.renderer?.getContents?.() ?? []).filter(c => c.doc?.documentElement)

const blockOf = node => {
  const el = node?.nodeType === 1 ? node : node?.parentElement
  const block = el?.closest?.(BLOCK)
  if (!block || block === block.ownerDocument.body) return null
  return block
}

const prepare = doc => {
  if (prepared.has(doc)) return
  prepared.add(doc)
  const Sheet = doc.defaultView?.CSSStyleSheet
  if (Sheet && 'adoptedStyleSheets' in doc) {
    const sheet = new Sheet()
    sheet.replaceSync(css)
    doc.adoptedStyleSheets = [...doc.adoptedStyleSheets, sheet]
  }
  doc.addEventListener('click', onClick, true)
}

// The bubble sits right after the block's last line of text, or, when that line is full, at the
// start of a line of its own. It has no box of its own to hit-test, so compare the tap with the
// end of the last text fragment and with the start of the block's last fragment (the box the
// paginator gave the block's end, which includes the wrapped bubble line).
const hitsBubble = (block, x, y) => {
  const doc = block.ownerDocument
  const range = doc.createRange()
  range.selectNodeContents(block)
  const rects = [...range.getClientRects()].filter(r => r.width || r.height)
  const last = rects[rects.length - 1]
  const frag = [...block.getClientRects()].filter(r => r.width || r.height).pop()
  if (!last || !frag) return false
  const style = doc.defaultView.getComputedStyle(block)
  const em = parseFloat(style.fontSize) || 16
  const slack = em * 0.6
  const reach = em * 3.2
  const within = (v, a, b) => v >= a && v <= b
  const mode = style.writingMode ?? ''
  if (mode.startsWith('vertical')) {
    const sameLine = within(x, last.left - slack, last.right + slack) && within(y, last.bottom - slack, last.bottom + reach)
    // vertical-rl wraps to the next column on the left, vertical-lr on the right.
    const next = mode === 'vertical-lr'
      ? within(x, last.right - slack, last.right + em * 2)
      : within(x, last.left - em * 2, last.left + slack)
    return sameLine || (next && within(y, frag.top - slack, frag.top + reach))
  }
  const rtl = style.direction === 'rtl'
  const onLine = within(y, last.top - slack, last.bottom + slack)
  const sameLine = onLine && (rtl ? within(x, last.left - reach, last.left + slack) : within(x, last.right - slack, last.right + reach))
  const below = within(y, last.bottom - slack / 2, frag.bottom + slack)
  const wrapped = below && (rtl ? within(x, frag.right - reach, frag.right + slack) : within(x, frag.left - slack, frag.left + reach))
  return sameLine || wrapped
}

const onClick = e => {
  if (!visible) return
  const block = blockOf(e.target)?.closest?.(`[${COUNT}]`)
  if (!block || !hitsBubble(block, e.clientX, e.clientY)) return
  const cfi = block.__zenCommentCfi
  if (!cfi) return
  e.preventDefault()
  e.stopImmediatePropagation()
  globalThis.flutter_inappwebview?.callHandler('onZenComments', { cfi })
}

const clearDoc = doc => {
  for (const el of marked.get(doc) ?? []) {
    el.removeAttribute(COUNT)
    el.removeAttribute(HOT)
    delete el.__zenCommentCfi
  }
  marked.set(doc, new Set())
}

const label = count => count > 99 ? '99+' : String(count)

const applyTo = ({ doc, index }) => {
  prepare(doc)
  clearDoc(doc)
  const items = visible ? wanted.get(index) : null
  if (!items?.length) return
  const set = marked.get(doc)
  for (const { cfi, count, hot } of items) {
    let block = null
    try {
      const resolved = view().resolveNavigation(cfi)
      if (resolved?.index !== index) continue
      const anchor = resolved.anchor(doc)
      block = blockOf(anchor?.startContainer ?? anchor)
      // A range collapsed at the start of the paragraph's contents points at the block itself.
      if (!block && anchor?.startContainer?.nodeType === 1) block = anchor.startContainer.closest?.(BLOCK)
    } catch (_) {
      continue
    }
    if (!block || !(count > 0)) continue
    block.setAttribute(COUNT, label(count))
    if (hot) block.setAttribute(HOT, '')
    block.__zenCommentCfi = cfi
    set.add(block)
  }
}

const applyAll = () => {
  for (const content of contents()) applyTo(content)
}

const watch = v => {
  if (!v || watched.has(v)) return
  watched.add(v)
  // Sections the paginator loads later (next chapter, scrolling) get their bubbles on load.
  v.addEventListener('load', e => { if (e.detail?.doc) applyTo(e.detail) })
}

/** Bubbles for one section: `items` is `[{cfi, count, hot}]` (an empty list clears it). */
export const setCounts = ({ section, items } = {}) => {
  if (!Number.isInteger(section)) return false
  watch(view())
  if (Array.isArray(items) && items.length) wanted.set(section, items)
  else wanted.delete(section)
  for (const content of contents()) if (content.index === section) applyTo(content)
  return true
}

/** Shows or hides every bubble without forgetting them. */
export const setVisible = value => {
  visible = value !== false
  watch(view())
  applyAll()
  return true
}

/** Forgets all bubbles (another book, or comments turned off). */
export const clear = () => {
  wanted.clear()
  applyAll()
  return true
}
