// A reading position in a book, paged by lines. Pages are `pageLines` lines; a page never
// spans two sections, like the app's paginated mode.
import { layoutSection, lineAnchor } from './layout.js'

const CACHE = 6

export class ReadingSession {
    /**
     * @param {{book: object, CFI: object, width: number, pageLines: number, imageLabel?: string}} options
     */
    constructor({ book, CFI, width, pageLines, imageLabel }) {
        this.book = book
        this.CFI = CFI
        this.width = width
        this.pageLines = Math.max(1, pageLines)
        this.imageLabel = imageLabel
        this.index = 0
        this.top = 0
        this.sizes = book.sections.map(s => (s.linear !== 'no' && s.size > 0 ? s.size : 0))
        this.sizeTotal = this.sizes.reduce((a, b) => a + b, 0)
        this.readable = book.sections.map((s, i) => s.linear !== 'no' || i === 0)
        this.#cache = new Map()
    }

    #cache
    #toc = null
    #tocLines = new Map() // "section:width" → [[toc position, line]]

    /** {doc, layout} of a section, laid out at the current width. */
    async section(index) {
        let entry = this.#cache.get(index)
        if (!entry) {
            const doc = await this.book.sections[index].createDocument()
            entry = { doc, width: null, layout: null }
            this.#cache.set(index, entry)
            if (this.#cache.size > CACHE) {
                const oldest = [...this.#cache.keys()].find(k => k !== this.index && k !== index)
                this.#cache.delete(oldest)
            }
        }
        if (entry.width !== this.width) {
            entry.layout = layoutSection(entry.doc, { width: this.width, imageLabel: this.imageLabel })
            entry.width = this.width
        }
        return entry
    }

    async lines() {
        return (await this.section(this.index)).layout.lines
    }

    /** The lines on screen now. */
    async page() {
        return (await this.lines()).slice(this.top, this.top + this.pageLines)
    }

    // --- Moving ------------------------------------------------------------------------------

    /** Next page; false at the end of the book. */
    async next() {
        const lines = await this.lines()
        if (this.top + this.pageLines < lines.length) {
            this.top += this.pageLines
            return true
        }
        return this.#enter(this.index + 1, 1, () => 0)
    }

    /** Previous page; false at the start of the book. */
    async prev() {
        if (this.top > 0) {
            this.top = Math.max(0, this.top - this.pageLines)
            return true
        }
        return this.#enter(this.index - 1, -1, lines =>
            Math.max(0, Math.floor((lines.length - 1) / this.pageLines) * this.pageLines))
    }

    async lineDown() {
        const lines = await this.lines()
        if (this.top + this.pageLines < lines.length) {
            this.top++
            return true
        }
        return this.next()
    }

    async lineUp() {
        if (this.top > 0) {
            this.top--
            return true
        }
        return this.prev()
    }

    async nextSection() {
        return this.#enter(this.index + 1, 1, () => 0)
    }

    async prevSection() {
        if (this.top > 0) {
            this.top = 0
            return true
        }
        return this.#enter(this.index - 1, -1, () => 0)
    }

    /** Moves to the first section from `index` on (in `step` direction) that has lines. */
    async #enter(index, step, topOf) {
        for (let i = index; i >= 0 && i < this.book.sections.length; i += step) {
            if (!this.readable[i]) continue
            const { layout } = await this.section(i)
            if (!layout.lines.length) continue
            this.index = i
            this.top = topOf(layout.lines)
            return true
        }
        return false
    }

    /** Re-lays out at a new width, keeping the first line on screen. */
    async setWidth(width) {
        if (width === this.width) return
        const anchor = await this.anchor()
        this.width = width
        this.top = anchor ? await this.#lineAt(anchor) : 0
    }

    setPageLines(n) {
        this.pageLines = Math.max(1, n)
    }

    // --- Positions ---------------------------------------------------------------------------

    /** The DOM point of the first line on screen. */
    async anchor() {
        const { layout } = await this.section(this.index)
        const line = layout.lines[this.top]
        return line ? lineAnchor(layout, line) : null
    }

    /** Point CFI of the first line on screen, as the app saves it. */
    async cfi() {
        const base = this.book.sections[this.index].cfi ?? this.CFI.fake.fromIndex(this.index)
        const anchor = await this.anchor()
        if (!anchor) return base
        const { doc } = await this.section(this.index)
        const range = doc.createRange()
        range.setStart(anchor.node, anchor.offset)
        range.collapse(true)
        return this.CFI.joinIndir(base, this.CFI.fromRange(range))
    }

    /**
     * Book-wide progress, 0–1, computed like foliate-js `SectionProgress`: sections weigh by
     * size, and the value is where the page on screen ends (what the app reports).
     */
    async fraction() {
        const { layout } = await this.section(this.index)
        const { lines, length } = layout
        const end = this.top + this.pageLines < lines.length ? lines[this.top + this.pageLines].pos / Math.max(1, length) : 1
        const before = this.sizes.slice(0, this.index).reduce((a, b) => a + b, 0)
        if (this.sizeTotal <= 0) return 0
        return Math.max(0, Math.min(1, (before + end * this.sizes[this.index]) / this.sizeTotal))
    }

    /** Opens at a saved position: the CFI when it resolves, else the fraction, else the start. */
    async open({ cfi, fraction } = {}) {
        if (cfi && await this.goToCfi(cfi).catch(() => false)) return
        if (Number.isFinite(fraction) && fraction > 0 && await this.goToFraction(fraction)) return
        if (!(await this.#enter(0, 1, () => 0))) {
            this.index = 0
            this.top = 0
        }
    }

    async goToCfi(cfi) {
        const resolved = this.book.resolveCFI ? this.book.resolveCFI(cfi) : this.#resolveCFI(cfi)
        if (!resolved || !(resolved.index >= 0) || resolved.index >= this.book.sections.length) return false
        return this.#goTo(resolved.index, resolved.anchor)
    }

    async goToHref(href) {
        const resolved = await this.book.resolveHref?.(href)
        if (!resolved || !(resolved.index >= 0)) return false
        return this.#goTo(resolved.index, resolved.anchor)
    }

    /** Book-wide fraction → section and line (inverse of `fraction`, via section sizes). */
    async goToFraction(fraction) {
        if (this.sizeTotal <= 0) return false
        let target = Math.max(0, Math.min(1, fraction)) * this.sizeTotal
        let index = this.sizes.findIndex(size => {
            if (target <= size && size > 0) return true
            target -= size
            return false
        })
        if (index < 0) index = this.sizes.findLastIndex(size => size > 0)
        if (index < 0) return false
        const { layout } = await this.section(index)
        const inSection = target / this.sizes[index]
        const pos = inSection * layout.length
        let line = layout.lines.findIndex(l => l.pos > pos)
        line = line < 0 ? layout.lines.length - 1 : Math.max(0, line - 1)
        this.index = index
        this.top = line
        return true
    }

    async #goTo(index, anchorFn) {
        const { doc, layout } = await this.section(index)
        const target = anchorFn ? anchorFn(doc) : 0
        let point = null
        if (target && typeof target === 'object') {
            if ('startContainer' in target) point = { node: target.startContainer, offset: target.startOffset }
            else if (target.parentNode) point = { node: target.parentNode, offset: Array.prototype.indexOf.call(target.parentNode.childNodes, target) }
        }
        this.index = index
        this.top = point ? await this.#lineAt(point) : 0
        if (!layout.lines.length) await this.#enter(index + 1, 1, () => 0)
        return true
    }

    /**
     * The line showing a DOM point. A point inside text (a saved reading position) is on the
     * last line starting at or before it; a point at an element boundary (a TOC target, an
     * image) starts the first line at or after it.
     */
    async #lineAt(point) {
        const { doc, layout } = await this.section(this.index)
        const range = doc.createRange()
        try {
            range.setStart(point.node, point.offset)
        } catch {
            return 0
        }
        range.collapse(true)
        const lines = layout.lines
        // order(i) <= 0: line i starts at or before the point.
        const order = i => {
            const anchor = lineAnchor(layout, lines[i])
            try {
                return anchor ? range.comparePoint(anchor.node, anchor.offset) : -1
            } catch {
                return -1
            }
        }
        const inText = point.node.nodeType === 3 || point.node.nodeType === 4
        let lo = 0
        let hi = lines.length - 1
        let found = inText ? 0 : lines.length - 1
        while (lo <= hi) {
            const mid = (lo + hi) >> 1
            const o = order(mid)
            if (inText ? o <= 0 : o < 0) {
                if (inText) found = mid
                lo = mid + 1
            } else {
                if (!inText) found = mid
                hi = mid - 1
            }
        }
        found = Math.max(0, found)
        // Blank spacer lines share the anchor of the heading they surround; start on text.
        const step = inText ? -1 : 1
        while (lines[found]?.kind === 'blank' && lines[found + step]) found += step
        return found
    }

    #resolveCFI(cfi) {
        const parts = this.CFI.parse(cfi)
        const index = this.CFI.fake.toIndex((parts.parent ?? parts).shift())
        const anchor = cfi.includes('!') ? doc => this.CFI.toRange(doc, parts) : () => 0
        return { index, anchor }
    }

    // --- Table of contents -------------------------------------------------------------------

    /** Flattened TOC: [{label, href, depth, index}] (index = section, null when unresolved). */
    async toc() {
        if (this.#toc) return this.#toc
        const out = []
        const walk = async (items, depth) => {
            for (const item of items ?? []) {
                let index = null
                try {
                    index = item.href ? (await this.book.resolveHref?.(item.href))?.index ?? null : null
                } catch { index = null }
                out.push({ label: (item.label ?? '').trim(), href: item.href, depth, index })
                await walk(item.subitems, depth + 1)
            }
        }
        await walk(this.book.toc, 0)
        this.#toc = out
        return out
    }

    /** Position of the current chapter in `toc()`, or -1. */
    async currentTocIndex() {
        const toc = await this.toc()
        let best = -1
        for (const [i, item] of toc.entries()) {
            if (item.index !== null && item.index < this.index && (best < 0 || toc[best].index <= item.index)) best = i
        }
        for (const [i, line] of await this.#tocLinesHere()) if (line <= this.top) best = i
        return best
    }

    /** TOC entries that point into the current section, with the line each one starts at. */
    async #tocLinesHere() {
        const key = `${this.index}:${this.width}`
        if (this.#tocLines.has(key)) return this.#tocLines.get(key)
        const toc = await this.toc()
        const { doc } = await this.section(this.index)
        const out = []
        for (const [i, item] of toc.entries()) {
            if (item.index !== this.index) continue
            let target = null
            try { target = (await this.book.resolveHref(item.href))?.anchor?.(doc) } catch { target = null }
            const point = target && typeof target === 'object' && target.parentNode
                ? { node: target.parentNode, offset: Array.prototype.indexOf.call(target.parentNode.childNodes, target) }
                : null
            out.push([i, point ? await this.#lineAt(point) : 0])
        }
        this.#tocLines.set(key, out)
        return out
    }
}
