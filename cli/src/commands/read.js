// `zenread read [book]`: sync the latest position, open the book in the terminal reader,
// save the position when leaving, and sync it.
import { createHash } from 'node:crypto'
import { readFile, stat } from 'node:fs/promises'
import path from 'node:path'
import { ReadingSession } from '../book/session.js'
import { loadConfig, readerSettings, updateConfig } from '../config.js'
import { describeSyncError, open, requireAccount, statusLine } from '../context.js'
import { shelf } from '../library.js'
import { pageLines, runReader, textWidth } from '../reader/tui.js'
import { SyncError } from '../sync/errors.js'
import { SyncEngine } from '../sync/engine.js'
import { LIMITS } from './config.js'

const SAVE_DELAY_MS = 3000

export async function read(ctx, query, values) {
    const { t, env, stdin, stdout } = ctx
    if (!stdin.isTTY || !stdout.isTTY) {
        ctx.err(t.read.needTerminal)
        return 1
    }
    // The book parsers (and jsdom) load while the records sync.
    const loadingBook = import('../book/open.js')
    loadingBook.catch(() => {})
    const config = await loadConfig(env)
    const settings = readerSettings(config)
    if (values.lines !== undefined) {
        const [min, max] = LIMITS.lines
        const n = /^\d+$/.test(values.lines) ? Number(values.lines) : NaN
        if (!(n >= min && n <= max)) {
            ctx.err(t.config.invalid('--lines', min, max))
            return 2
        }
        settings.lines = n
    }
    if (values.disguise) settings.disguise = true
    const startLines = settings.lines
    const status = statusLine(ctx.stderr)

    // The library (and, unless --offline, the cloud) of the saved account, if there is one.
    let library = null
    let engine = null
    if (config.account) {
        library = open(ctx, config.account).library
        const account = values.offline ? null : await requireAccount(ctx)
        if (account) engine = new SyncEngine({ transport: open(ctx, account).transport, library, device: config.device })
    }
    const syncRecords = async () => {
        try {
            await engine.sync({ downloadBooks: false })
            return null
        } catch (e) {
            if (e instanceof SyncError) return describeSyncError(t, e)
            if (e?.code === 'LOCKED') return t.locked
            throw e
        }
    }
    if (engine) {
        status(t.read.syncing)
        const failure = await syncRecords()
        status(null)
        if (failure) {
            ctx.err(t.read.syncFailed(failure))
            engine = null
        }
    }

    // Which book, and its file.
    let book = null
    let file
    let bytes
    if (query && (await stat(query).catch(() => null))?.isFile()) {
        file = path.resolve(query)
        if (library) {
            // Read once: hashed here, parsed below.
            bytes = await readFile(file)
            const id = createHash('sha256').update(bytes).digest('hex')
            book = (await library.books()).books.find(b => b.id === id) ?? null
        }
        if (!book) ctx.err(t.read.localOnly)
    } else {
        if (!library) {
            ctx.err(t.notLoggedIn)
            return 1
        }
        const books = shelf((await library.books()).books, values.private)
        if (!books.length) {
            ctx.err(t.read.noBooks)
            return 1
        }
        const matches = pick(books, query)
        if (!matches.length) {
            ctx.err(t.read.notFound(query))
            return 1
        }
        if (matches.length > 1) {
            ctx.err(t.read.ambiguous(query))
            for (const b of matches) ctx.err(`  ${books.indexOf(b) + 1}  ${b.title}${b.author ? ` — ${b.author}` : ''}`)
            return 1
        }
        book = matches[0]
        file = book.file
        if (!book.downloaded) {
            if (!engine) {
                ctx.err(t.read.notDownloaded(book.title))
                return 1
            }
            status(t.read.downloading(book.title))
            const found = await engine.downloadBook(book).finally(() => status(null))
            if (!found) {
                ctx.err(t.read.missingInCloud(book.title))
                return 1
            }
        }
    }

    status(t.read.opening(book?.title ?? path.basename(file)))
    let opened
    try {
        const { openBook } = await loadingBook
        opened = await openBook(file, bytes)
    } catch (e) {
        status(null)
        if (e?.code === 'UNSUPPORTED_FORMAT') {
            ctx.err(t.read.unsupported)
            return 1
        }
        throw e
    }
    const title = book?.title ?? metadataTitle(opened.book.metadata) ?? path.basename(file)
    const session = new ReadingSession({
        book: opened.book,
        CFI: opened.CFI,
        width: textWidth(stdout.columns || 80, settings.width),
        pageLines: pageLines(stdout.rows || 24, settings.lines),
        imageLabel: t.reader.imageLabel,
    })
    await session.open({ cfi: book?.location, fraction: book?.progress })
    status(null)

    // Saving: a few seconds after the last page turn, when leaving, and on SIGHUP/SIGTERM.
    const initial = await session.cfi()
    let saved = initial
    let fraction = await session.fraction()
    let saving = Promise.resolve()
    const save = () => {
        saving = saving.then(async () => {
            if (!library || !book) return
            const cfi = await session.cfi()
            if (cfi === saved) return
            fraction = await session.fraction()
            await library.setProgress(book.id, { location: cfi, progress: fraction }, { device: config.device })
            saved = cfi
        })
        return saving
    }
    let timer = null
    const onTurn = () => {
        clearTimeout(timer)
        timer = setTimeout(() => save().catch(() => {}), SAVE_DELAY_MS)
        timer.unref?.()
    }
    const signals = ['SIGHUP', 'SIGTERM']
    const onSignal = signal => {
        stdout.write('\x1b[?25h\x1b[?1049l')
        stdin.setRawMode?.(false)
        save().catch(() => {}).finally(() => process.exit(signal === 'SIGHUP' ? 129 : 143))
    }
    for (const s of signals) process.on(s, onSignal)

    let result
    try {
        result = await runReader({ session, title, settings, t: t.reader, input: stdin, output: stdout, onTurn })
    } finally {
        clearTimeout(timer)
        for (const s of signals) process.off(s, onSignal)
    }
    await save()

    if (result.lines !== startLines) {
        await updateConfig(c => { c.reader = { ...(c.reader ?? {}), lines: result.lines } }, env)
    }
    if (saved !== initial) {
        const percent = `${(Math.round(fraction * 1000) / 10).toFixed(1)}%`
        // In disguise, leave the real terminal as it was: no message about the book.
        const say = settings.disguise ? () => {} : line => ctx.out(line)
        if (engine) {
            status(t.read.syncing)
            const failure = await syncRecords()
            status(null)
            if (failure) ctx.err(`${failure}\n${t.read.savedLocally(percent)}`)
            else say(t.read.synced(percent))
        } else {
            say(t.read.savedLocally(percent))
        }
    }
    return 0
}

/** Books matching a query: a number from `ls`, an id prefix, or part of the title or author. */
export function pick(books, query) {
    if (!query) return books.slice(0, 1)
    if (/^\d+$/.test(query) && Number(query) >= 1 && Number(query) <= books.length) return [books[Number(query) - 1]]
    const q = query.toLowerCase()
    if (/^[0-9a-f]{8,64}$/.test(q)) {
        const byId = books.filter(b => b.id.startsWith(q))
        if (byId.length) return byId
    }
    const exact = books.filter(b => b.title.toLowerCase() === q)
    if (exact.length) return exact
    return books.filter(b => b.title.toLowerCase().includes(q) || (b.author ?? '').toLowerCase().includes(q))
}

function metadataTitle(metadata) {
    const title = metadata?.title
    if (typeof title === 'string') return title.trim() || null
    if (title && typeof title === 'object') return Object.values(title).find(v => typeof v === 'string') ?? null
    return null
}
