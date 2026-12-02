// Lays out one section document as terminal lines.
//
// Every character of the laid-out text remembers the DOM point it came from (text node +
// offset, or element boundary for images and line breaks), so a line can be turned into the
// same point CFI foliate-js would compute in the app, and a CFI from the app can be turned
// back into a line.
import { eastAsianWidth } from 'get-east-asian-width'

const BLOCKS = new Set(['address', 'article', 'aside', 'blockquote', 'body', 'caption', 'center', 'dd', 'details',
    'dialog', 'div', 'dl', 'dt', 'fieldset', 'figcaption', 'figure', 'footer', 'form', 'h1', 'h2', 'h3', 'h4',
    'h5', 'h6', 'header', 'hgroup', 'li', 'main', 'nav', 'ol', 'p', 'pre', 'section', 'summary', 'table',
    'tbody', 'thead', 'tfoot', 'tr', 'ul'])
const SKIP = new Set(['head', 'script', 'style', 'template', 'noscript', 'title', 'rt', 'rp'])
const IMAGES = new Set(['img', 'image', 'svg'])
const HEADINGS = new Set(['h1', 'h2', 'h3', 'h4', 'h5', 'h6'])
const WHITESPACE = /[ \t\n\r\f]/

/** Characters that may not start a line (kinsoku), and that may not end one. */
const NO_START = new Set([...'，。、；：！？）》」』】〕〉〗’”…‥·・—～ー々〻ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ,.;:!?)]}%'])
const NO_END = new Set([...'（《「『【〔〈〖‘“([{'])

/** Display width of one code point in terminal cells. */
export function cellWidth(cp) {
    if (cp < 0x20 || (cp >= 0x7f && cp < 0xa0)) return 0
    if (cp === 0x200b || cp === 0x200c || cp === 0x200d || cp === 0xfeff || cp === 0xad) return 0
    if (/\p{M}/u.test(String.fromCodePoint(cp))) return 0
    return eastAsianWidth(cp)
}

const isWide = cp => eastAsianWidth(cp) === 2
const localName = el => (el.localName ?? el.nodeName ?? '').toLowerCase().replace(/^.*:/, '')
const childIndex = node => Array.prototype.indexOf.call(node.parentNode.childNodes, node)

function hidden(el) {
    if (el.hasAttribute?.('hidden')) return true
    const style = el.getAttribute?.('style') ?? ''
    return /display\s*:\s*none/i.test(style)
}

/**
 * Paragraphs of a section: {kind: 'text'|'heading'|'pre'|'image'|'rule', text, nodes, offsets,
 * block}. `nodes[i]`/`offsets[i]` is the DOM point of `text[i]` (UTF-16 units); null for
 * characters the layout adds (list bullets, cell gaps). `block` is the point before the
 * element the paragraph starts at.
 */
export function extractParagraphs(doc, { imageLabel = 'Image' } = {}) {
    const paragraphs = []
    const kinds = ['text']
    let cur = null
    let pendingSpace = null

    const start = (kind, block) => {
        cur = { kind, text: '', nodes: [], offsets: [], block }
        pendingSpace = null
    }
    const flush = () => {
        if (cur && (cur.text.trim() || cur.kind === 'image' || cur.kind === 'rule')) paragraphs.push(cur)
        cur = null
        pendingSpace = null
    }
    const ensure = node => {
        if (!cur) start(kinds.at(-1), { node: node.parentNode ?? node, offset: node.parentNode ? childIndex(node) : 0 })
    }
    const push = (text, node, offset) => {
        for (let i = 0; i < text.length; i++) {
            cur.text += text[i]
            cur.nodes.push(node)
            cur.offsets.push(node === null ? 0 : offset + i)
        }
    }
    const lastCodePoint = () => {
        const t = cur.text
        if (!t) return null
        const cp = t.codePointAt(t.length - 1)
        return cp >= 0xdc00 && cp <= 0xdfff && t.length > 1 ? t.codePointAt(t.length - 2) : cp
    }

    const text = node => {
        ensure(node)
        const data = node.data
        if (cur.kind === 'pre') {
            push(data.replace(/\t/g, ' '), node, 0)
            return
        }
        for (let i = 0; i < data.length; i++) {
            const ch = data[i]
            if (WHITESPACE.test(ch)) {
                if (cur.text && cur.text.at(-1) !== '\n') {
                    pendingSpace ??= { node, offset: i, lineBreak: false }
                    if (ch === '\n' || ch === '\r') pendingSpace.lineBreak = true
                }
                continue
            }
            if (pendingSpace) {
                // A source line break between two CJK characters is not a space (CSS Text
                // segment break transformation); a real space between them stays.
                const prev = lastCodePoint()
                const join = pendingSpace.lineBreak && prev !== null && isWide(prev) && isWide(data.codePointAt(i))
                if (!join) push(' ', pendingSpace.node, pendingSpace.offset)
                pendingSpace = null
            }
            push(ch, node, i)
        }
    }

    const element = el => {
        const name = localName(el)
        if (SKIP.has(name) || hidden(el)) return
        const point = el.parentNode ? { node: el.parentNode, offset: childIndex(el) } : { node: el, offset: 0 }
        if (IMAGES.has(name)) {
            flush()
            const alt = (el.getAttribute?.('alt') ?? el.getAttribute?.('title') ?? '').trim()
            start('image', point)
            push(alt ? `[${imageLabel}: ${alt}]` : `[${imageLabel}]`, null, 0)
            flush()
            return
        }
        if (name === 'hr') {
            flush()
            start('rule', point)
            flush()
            return
        }
        if (name === 'br') {
            ensure(el)
            pendingSpace = null
            push('\n', point.node, point.offset)
            return
        }
        const block = BLOCKS.has(name)
        if (block) {
            flush()
            kinds.push(HEADINGS.has(name) ? 'heading' : name === 'pre' ? 'pre' : kinds.at(-1))
            start(kinds.at(-1), point)
            if (name === 'li') push('• ', null, 0)
        } else if ((name === 'td' || name === 'th') && cur && cur.text) {
            push('  ', null, 0)
            pendingSpace = null
        }
        for (let child = el.firstChild; child; child = child.nextSibling) visit(child)
        if (block) {
            flush()
            kinds.pop()
        }
    }

    const visit = node => {
        if (node.nodeType === 3 || node.nodeType === 4) text(node)
        else if (node.nodeType === 1) element(node)
    }

    const body = doc.body ?? doc.querySelector?.('body') ?? doc.documentElement
    if (body) for (let child = body.firstChild; child; child = child.nextSibling) visit(child)
    flush()
    return paragraphs
}

/**
 * Wraps paragraphs into lines no wider than `width` cells:
 * {text, kind, para, start, end, pos}. `start`/`end` index the paragraph's text (UTF-16);
 * `pos` is the offset of the line's first character in the whole section's text.
 * Blank spacer lines have kind 'blank'.
 */
export function wrapParagraphs(paragraphs, width) {
    const lines = []
    let pos = 0
    paragraphs.forEach((p, para) => {
        const blank = () => lines.push({ text: '', kind: 'blank', para, start: 0, end: 0, pos })
        if (p.kind === 'heading' && lines.length && lines.at(-1).kind !== 'blank') blank()
        if (p.kind === 'rule') {
            lines.push({ text: center('*  *  *', width), kind: 'rule', para, start: 0, end: 0, pos })
        } else if (p.kind === 'image') {
            lines.push(...wrapText(p.text, 0, width, '').map(l => ({ ...l, text: center(l.text, width), kind: 'image', para, pos: pos + l.start })))
        } else {
            const indent = p.kind === 'text' ? indentFor(p.text) : ''
            let segmentStart = 0
            for (const segment of p.text.split('\n')) {
                for (const line of wrapText(segment, segmentStart, width, segmentStart === 0 ? indent : '')) {
                    lines.push({ ...line, kind: p.kind, para, pos: pos + line.start })
                }
                segmentStart += segment.length + 1
            }
        }
        if (p.kind === 'heading') blank()
        pos += p.text.length
    })
    while (lines.length && lines.at(-1).kind === 'blank') lines.pop()
    return lines
}

// Two full-width cells for CJK paragraphs, as the app's default 2em first-line indent;
// two cells for other scripts. Text that brings its own indent keeps it.
function indentFor(text) {
    const first = text.codePointAt(0)
    if (first === undefined || first === 0x3000 || first === 0xa0 || text.startsWith('• ')) return ''
    return isWide(first) ? '    ' : '  '
}

const textWidth = text => [...text].reduce((w, ch) => w + cellWidth(ch.codePointAt(0)), 0)

function center(text, width) {
    const space = Math.max(0, Math.floor((width - textWidth(text)) / 2))
    return ' '.repeat(space) + text
}

/** Greedy line breaking with CJK break opportunities and simple kinsoku. */
function wrapText(text, offset, width, indent) {
    const chars = []
    for (let i = 0; i < text.length;) {
        const cp = text.codePointAt(i)
        const len = cp > 0xffff ? 2 : 1
        chars.push({ i, cp, ch: text.slice(i, i + len), w: cellWidth(cp) })
        i += len
    }
    const out = []
    const available = Math.max(4, width)
    let s = 0
    let first = true
    while (s < chars.length) {
        // Leading spaces of continuation lines are dropped.
        if (!first) while (s < chars.length && chars[s].ch === ' ') s++
        if (s >= chars.length) break
        const prefix = first ? indent : ''
        let used = textWidth(prefix)
        let e = s
        let lastBreak = -1
        while (e < chars.length && used + chars[e].w <= available) {
            used += chars[e].w
            e++
            if (e < chars.length && canBreak(chars[e - 1], chars[e])) lastBreak = e
        }
        if (e < chars.length && chars[e].ch !== ' ') {
            if (NO_START.has(chars[e].ch) && used + chars[e].w <= available + 2) {
                // Hang closing punctuation in the margin rather than start a line with it.
                used += chars[e].w
                e++
            } else if (lastBreak > s) {
                e = lastBreak
            }
            if (e - s > 1 && NO_END.has(chars[e - 1].ch)) e--
            if (e === s) e = s + 1
        }
        let end = e
        while (end > s && chars[end - 1].ch === ' ') end--
        const startUnit = chars[s].i
        const endUnit = end < chars.length ? chars[end].i : text.length
        out.push({ text: prefix + text.slice(startUnit, endUnit), start: offset + startUnit, end: offset + endUnit })
        s = e
        first = false
    }
    if (!chars.length) out.push({ text: '', start: offset, end: offset })
    return out
}

function canBreak(a, b) {
    if (b.ch === ' ') return false
    if (a.ch === ' ' || a.ch === '　') return true
    if (NO_START.has(b.ch) || NO_END.has(a.ch)) return false
    if (a.w === 2 || b.w === 2) return true
    return a.ch === '-' || a.ch === '/' || a.ch === '—'
}

/** Lays out a section: {paragraphs, lines, length} (length = characters of text). */
export function layoutSection(doc, { width, imageLabel } = {}) {
    const paragraphs = extractParagraphs(doc, { imageLabel })
    const lines = wrapParagraphs(paragraphs, width)
    const length = paragraphs.reduce((n, p) => n + p.text.length, 0)
    return { paragraphs, lines, length }
}

/** The DOM point a line starts at. */
export function lineAnchor(layout, line) {
    const p = layout.paragraphs[line.para]
    if (!p) return null
    for (let i = line.start; i < p.text.length; i++) {
        if (p.nodes[i]) return { node: p.nodes[i], offset: p.offsets[i] }
    }
    return p.block
}
