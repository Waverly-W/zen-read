// Full-screen terminal reader: one page of `pageLines` lines between a header (title,
// chapter) and a footer (progress), plus table-of-contents and help screens.
import { truncate } from '../table.js'
import { disguisePageLines, renderDisguise, shellIdentity } from './disguise.js'

const ESC = '\x1b['
const BOLD = s => `${ESC}1m${s}${ESC}22m`
const DIM = s => `${ESC}2m${s}${ESC}22m`
const INVERSE = s => `${ESC}7m${s}${ESC}27m`

const DEFAULT_WIDTH = 80
export const MIN_LINES = 1
export const MAX_LINES = 500

/** Text column width for a terminal: the setting when it fits, else what the terminal allows. */
export function textWidth(columns, setting) {
    const room = Math.max(10, columns - 4)
    return Math.max(10, Math.min(setting ?? DEFAULT_WIDTH, room))
}

/** Lines per page: the setting, capped by the rows between header and footer. */
export function pageLines(rows, setting) {
    const room = Math.max(1, rows - 2)
    return setting ? Math.min(setting, room) : room
}

/** Terminal keys → actions. */
export function parseKeys(data) {
    const keys = []
    const s = String(data)
    for (let i = 0; i < s.length;) {
        const rest = s.slice(i)
        const seq = /^\x1b(\[[0-9;]*[~A-Za-z]|O[A-Za-z])/.exec(rest)
        if (seq) {
            keys.push({ '[A': 'up', '[B': 'down', '[C': 'right', '[D': 'left', '[5~': 'pageup', '[6~': 'pagedown',
                '[H': 'home', '[1~': 'home', '[F': 'end', '[4~': 'end', 'OA': 'up', 'OB': 'down', 'OC': 'right',
                'OD': 'left', 'OH': 'home', 'OF': 'end' }[seq[1]] ?? 'unknown')
            i += seq[0].length
            continue
        }
        const ch = String.fromCodePoint(s.codePointAt(i))
        keys.push({ '\x1b': 'escape', '\r': 'enter', '\n': 'enter', '\x03': 'ctrl-c', '\x04': 'ctrl-d', '\x7f': 'backspace', '\b': 'backspace', ' ': 'space' }[ch] ?? ch)
        i += ch.length
    }
    return keys
}

const ACTIONS = {
    next: ['space', 'pagedown', 'right', 'l', 'n', 'f'],
    prev: ['pageup', 'left', 'h', 'p', 'b', 'backspace'],
    down: ['down', 'j', 'enter'],
    up: ['up', 'k'],
    nextChapter: [']'],
    prevChapter: ['['],
    toc: ['t'],
    more: ['+', '='],
    fewer: ['-', '_'],
    help: ['?'],
    quit: ['q', 'Q', 'ctrl-c', 'escape'],
}
const actionOf = key => Object.keys(ACTIONS).find(a => ACTIONS[a].includes(key)) ?? null

/**
 * The rows of one reading screen (with ANSI styles), exactly `rows` long.
 * @param {{title: string, chapter: string, lines: object[], pageLines: number, columns: number,
 *          rows: number, width: number, footer: string, note?: string}} frame
 */
export function renderPage({ title, chapter, lines, pageLines: count, columns, rows, width, footer, note }) {
    const margin = ' '.repeat(Math.max(0, Math.floor((columns - width) / 2)))
    const out = [DIM(margin + truncate([title, chapter].filter(Boolean).join(' · '), Math.max(1, columns - margin.length - 1)))]
    for (let i = 0; i < count; i++) {
        const line = lines[i]
        if (!line) { out.push(''); continue }
        const text = margin + line.text
        out.push(line.kind === 'heading' ? BOLD(text) : line.kind === 'image' || line.kind === 'rule' ? DIM(text) : text)
    }
    // The footer sits right under a page that is shorter than the screen, else on the last row.
    const status = DIM(margin + truncate(note ?? footer, Math.max(1, columns - margin.length - 1)))
    if (out.length + 2 < rows) {
        out.push('', status)
        while (out.length < rows) out.push('')
        return out
    }
    while (out.length < rows - 1) out.push('')
    out.length = Math.max(0, rows - 1)
    out.push(status)
    return out
}

/** Rows of a list screen with a highlighted entry, scrolled to keep it visible. */
export function renderList({ heading, items, selected, columns, rows, hint }) {
    const room = Math.max(1, rows - 3)
    const first = Math.max(0, Math.min(selected - Math.floor(room / 2), items.length - room))
    const out = [BOLD(truncate(heading, columns - 1)), '']
    for (let i = first; i < Math.min(items.length, first + room); i++) {
        const text = truncate(items[i], columns - 1)
        out.push(i === selected ? INVERSE(text) : text)
    }
    while (out.length < rows - 1) out.push('')
    out.length = Math.max(1, rows - 1)
    out.push(DIM(truncate(hint, columns - 1)))
    return out
}

/**
 * Runs the reader until the user quits. Returns {moved, lines} where `lines` is the
 * lines-per-page setting after any +/- changes (null = fill the terminal).
 *
 * In disguise mode (`settings.disguise`) the page is drawn as command output in a fake
 * shell session; q and Esc hide and show it, Ctrl-C and Ctrl-D quit.
 *
 * @param {{session: import('../book/session.js').ReadingSession, title: string,
 *          settings: {lines: number|null, width: number|null, disguise?: boolean},
 *          t: object, input: NodeJS.ReadStream, output: NodeJS.WriteStream, onTurn?: () => void,
 *          shell?: {user: string, host: string, cwd: string}, seed?: number, now?: () => Date}} options
 */
export async function runReader({ session, title, settings, t, input, output, onTurn = () => {},
    shell = shellIdentity(), seed = Math.floor(Math.random() * 2 ** 31), now = () => new Date() }) {
    const disguise = Boolean(settings.disguise)
    let lines = settings.lines ?? null
    let hidden = false
    let mode = 'read'
    let tocItems = []
    let tocSelected = 0
    let note = null
    let moved = false
    const size = () => ({ columns: output.columns || 80, rows: output.rows || 24 })

    const fit = async () => {
        const { columns, rows } = size()
        await session.setWidth(textWidth(columns, settings.width))
        session.setPageLines(perPage(rows))
    }
    const perPage = rows => (disguise ? disguisePageLines : pageLines)(rows, lines)

    const draw = async () => {
        const { columns, rows } = size()
        let frame
        let cursor = null
        if (mode === 'help') {
            const items = disguise ? [...t.help.slice(0, -1), ...t.helpDisguise] : t.help
            frame = renderList({ heading: t.helpTitle, items, selected: -1, columns, rows, hint: t.helpHint })
        } else if (mode === 'toc') {
            frame = renderList({ heading: t.tocTitle, items: tocItems.map(i => `${'  '.repeat(i.depth)}${i.label || '—'}`), selected: tocSelected, columns, rows, hint: t.tocHint })
        } else if (disguise) {
            const screen = renderDisguise({ page: await session.page(), first: session.top, section: session.index, columns, rows,
                percent: (await session.fraction()) * 100, hidden, shell, now: now(), seed })
            frame = screen.lines
            cursor = screen.cursor
        } else {
            const toc = await session.toc()
            const chapter = toc[await session.currentTocIndex()]?.label ?? ''
            const all = await session.lines()
            const page = Math.floor(session.top / session.pageLines) + 1
            const pages = Math.max(1, Math.ceil(all.length / session.pageLines))
            const percent = `${((await session.fraction()) * 100).toFixed(1)}%`
            let footer = t.footer({ percent, page, pages })
            if (lines && lines > rows - 2) footer = `${footer}  ${t.tooFewRows(rows - 2)}`
            frame = renderPage({ title, chapter, lines: await session.page(), pageLines: session.pageLines, columns, rows, width: session.width, footer, note })
        }
        note = null
        const place = cursor ? `${ESC}${cursor.row};${cursor.col}H${ESC}?25h` : ''
        output.write(`${ESC}?25l${ESC}H${frame.map(r => `${r}${ESC}K`).join('\r\n')}${ESC}J${place}`)
    }

    const turn = async move => {
        if (await move()) {
            moved = true
            onTurn()
        } else {
            note = t.edge
        }
    }

    const handle = async key => {
        if (mode === 'help') {
            mode = 'read'
            return true
        }
        if (mode === 'toc') {
            if (key === 'down' || key === 'j') tocSelected = Math.min(tocItems.length - 1, tocSelected + 1)
            else if (key === 'up' || key === 'k') tocSelected = Math.max(0, tocSelected - 1)
            else if (key === 'pagedown' || key === 'space') tocSelected = Math.min(tocItems.length - 1, tocSelected + size().rows - 3)
            else if (key === 'pageup') tocSelected = Math.max(0, tocSelected - (size().rows - 3))
            else if (key === 'enter' || key === 'l' || key === 'right') {
                const item = tocItems[tocSelected]
                if (item?.href && await session.goToHref(item.href)) {
                    moved = true
                    onTurn()
                }
                mode = 'read'
            } else if (['q', 'escape', 't', 'h', 'left', 'ctrl-c'].includes(key)) mode = 'read'
            return true
        }
        if (disguise) {
            if (key === 'q' || key === 'escape') {
                hidden = !hidden
                return true
            }
            if (key === 'ctrl-c' || key === 'ctrl-d') return false
            if (hidden) return true
        }
        switch (actionOf(key)) {
            case 'next': await turn(() => session.next()); break
            case 'prev': await turn(() => session.prev()); break
            case 'down': await turn(() => session.lineDown()); break
            case 'up': await turn(() => session.lineUp()); break
            case 'nextChapter': await turn(() => session.nextSection()); break
            case 'prevChapter': await turn(() => session.prevSection()); break
            case 'toc':
                tocItems = await session.toc()
                if (!tocItems.length) {
                    note = t.noToc
                    break
                }
                tocSelected = Math.max(0, await session.currentTocIndex())
                mode = 'toc'
                break
            case 'more':
            case 'fewer': {
                const room = Math.max(1, size().rows - 2)
                const more = actionOf(key) === 'more'
                const current = Math.min(lines ?? session.pageLines, room)
                const next = Math.max(MIN_LINES, Math.min(MAX_LINES, current + (more ? 1 : -1)))
                // Past the room, normal mode goes back to filling the terminal; disguise keeps
                // a number, since its automatic size leaves room for fake output.
                lines = more && next >= room ? (disguise ? room : null) : next
                session.setPageLines(perPage(size().rows))
                note = lines ? t.linesSet(lines) : t.linesAuto(room)
                break
            }
            case 'help': mode = 'help'; break
            case 'quit': return false
            default: return true
        }
        return true
    }

    await fit()
    const wasRaw = input.isRaw
    input.setRawMode?.(true)
    input.setEncoding?.('utf8')
    output.write(`${ESC}?1049h${ESC}?25l`)
    const restore = () => {
        output.write(`${ESC}?25h${ESC}?1049l`)
        input.setRawMode?.(wasRaw ?? false)
        input.pause?.()
    }
    try {
        await draw()
        await new Promise((resolve, reject) => {
            let busy = Promise.resolve()
            const onResize = () => { busy = busy.then(fit).then(draw).catch(reject) }
            const onData = data => {
                busy = busy.then(async () => {
                    for (const key of parseKeys(data)) {
                        if (!(await handle(key))) {
                            input.off('data', onData)
                            output.off?.('resize', onResize)
                            resolve()
                            return
                        }
                    }
                    await draw()
                }).catch(reject)
            }
            input.on('data', onData)
            output.on?.('resize', onResize)
            input.resume?.()
        })
    } finally {
        restore()
    }
    return { moved, lines }
}
