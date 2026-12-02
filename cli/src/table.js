// Column layout that respects East Asian wide characters (a CJK character takes two cells).
import stringWidth from 'string-width'

const segmenter = new Intl.Segmenter(undefined, { granularity: 'grapheme' })

/** `text` cut to at most `width` cells, with … when cut. */
export function truncate(text, width) {
    if (stringWidth(text) <= width) return text
    if (width <= 0) return ''
    let out = ''
    let used = 0
    for (const { segment } of segmenter.segment(text)) {
        const w = stringWidth(segment)
        if (used + w > width - 1) break
        out += segment
        used += w
    }
    return `${out}…`
}

export const pad = (text, width, right = false) => {
    const space = ' '.repeat(Math.max(0, width - stringWidth(text)))
    return right ? space + text : text + space
}

/**
 * Renders rows (arrays of strings) under `headers`, fitting `maxWidth` by shrinking the
 * columns listed in `flexible` (indices), widest first.
 */
export function renderTable(headers, rows, { maxWidth = 80, flexible = [], rightAligned = [], gap = 2 } = {}) {
    const widths = headers.map((h, i) => Math.max(stringWidth(h), ...rows.map(r => stringWidth(r[i]))))
    const minimum = 8
    const total = () => widths.reduce((a, b) => a + b, 0) + gap * (widths.length - 1)
    while (total() > maxWidth) {
        const candidates = flexible.filter(i => widths[i] > minimum)
        if (!candidates.length) break
        const widest = candidates.reduce((a, b) => (widths[b] > widths[a] ? b : a))
        widths[widest] = Math.max(minimum, widths[widest] - (total() - maxWidth))
    }
    const line = cells => cells
        .map((cell, i) => pad(truncate(cell, widths[i]), widths[i], rightAligned.includes(i)))
        .join(' '.repeat(gap))
        .trimEnd()
    return [line(headers), ...rows.map(line)].join('\n')
}
