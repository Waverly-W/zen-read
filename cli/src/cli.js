import { readFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'
import { loadConfig, paths, removeAccount, removeData, saveConfig } from './config.js'
import { describeSyncError, open, requireAccount, statusLine } from './context.js'
import { shelf } from './library.js'
import { messages } from './messages.js'
import { ask, askHidden } from './prompt.js'
import { configure } from './commands/config.js'
import { SyncError } from './sync/errors.js'
import { SyncEngine } from './sync/engine.js'
import { renderTable } from './table.js'
import { baseUrl } from './transport/webdav.js'

const VERSION = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version

const OPTIONS = {
    user: { type: 'string', short: 'u' },
    'no-sync': { type: 'boolean' },
    'no-books': { type: 'boolean' },
    private: { type: 'boolean' },
    json: { type: 'boolean' },
    purge: { type: 'boolean' },
    lines: { type: 'string' },
    offline: { type: 'boolean' },
    disguise: { type: 'boolean' },
    help: { type: 'boolean', short: 'h' },
    version: { type: 'boolean', short: 'v' },
}

/**
 * Runs one command. Returns the exit status. `io` replaces the process streams, environment
 * and fetch in tests.
 */
export async function main(argv, io = {}) {
    const env = io.env ?? process.env
    const stdout = io.stdout ?? process.stdout
    const stderr = io.stderr ?? process.stderr
    const stdin = io.stdin ?? process.stdin
    const t = messages(env)
    const ctx = { env, stdout, stderr, stdin, t, fetch: io.fetch ?? globalThis.fetch, out: s => stdout.write(`${s}\n`), err: s => stderr.write(`${s}\n`) }

    let parsed
    try {
        parsed = parseArgs({ args: argv, options: OPTIONS, allowPositionals: true, strict: true })
    } catch (e) {
        ctx.err(e.message)
        return 2
    }
    const { values, positionals } = parsed
    const [command, ...rest] = positionals
    if (values.version) {
        ctx.out(VERSION)
        return 0
    }
    if (values.help || !command || command === 'help') {
        ctx.out(t.usage)
        return command || values.help ? 0 : 2
    }
    try {
        switch (command) {
            case 'login': return await login(ctx, rest[0], values)
            case 'sync': return await sync(ctx, values)
            case 'ls':
            case 'list': return await list(ctx, values)
            case 'read': {
                // Loaded on demand: the reader pulls in jsdom, which the other commands never need.
                const { read } = await import('./commands/read.js')
                return await read(ctx, rest[0], values)
            }
            case 'config': return await configure(ctx, rest)
            case 'logout': return await logout(ctx, values)
            default:
                ctx.err(t.unknownCommand(command))
                return 2
        }
    } catch (e) {
        return report(ctx, e)
    }
}

// --- Commands --------------------------------------------------------------------------------

async function login(ctx, urlArg, values) {
    const { t, env, stdin } = ctx
    const config = await loadConfig(env)
    const interactive = !!stdin.isTTY
    const url = urlArg ?? (interactive ? await ask(t.promptUrl, { input: stdin, output: ctx.stderr }) : config.account?.url)
    if (!url) {
        ctx.err(t.usage)
        return 2
    }
    baseUrl(url) // validate before asking for anything else
    const username = values.user ?? (interactive ? await ask(t.promptUser, { input: stdin, output: ctx.stderr }) : config.account?.username ?? '')
    let password = env.ZENREAD_PASSWORD
    const fromEnv = !!password
    if (!password) {
        if (!interactive) {
            ctx.err(t.passwordRequired)
            return 2
        }
        password = await askHidden(t.promptPassword, { input: stdin, output: ctx.stderr })
    }

    const account = { url: url.trim(), username, password }
    const { transport, library } = open(ctx, account)
    ctx.err(t.connecting(transport.label))
    const engine = new SyncEngine({ transport, library, device: config.device })
    const hasData = await engine.testConnection()

    // A password from the environment stays there; only a typed one is saved.
    await saveConfig({ ...config, account: fromEnv ? { url: account.url, username } : account }, env)
    ctx.out(t.loggedIn(transport.label))
    if (!fromEnv) ctx.err(t.passwordSaved(path.join(paths(env).configDir, 'config.json')))
    if (!hasData) {
        ctx.out(t.cloudNoData)
        return 0
    }
    ctx.out(t.cloudHasData)
    if (values['no-sync']) return 0
    return runSync(ctx, engine, values)
}

async function sync(ctx, values) {
    const account = await requireAccount(ctx)
    if (!account) return 1
    const config = await loadConfig(ctx.env)
    const { transport, library } = open(ctx, account)
    return runSync(ctx, new SyncEngine({ transport, library, device: config.device }), values)
}

async function runSync(ctx, engine, values) {
    const { t } = ctx
    const status = statusLine(ctx.stderr)
    let result
    try {
        result = await engine.sync({
            downloadBooks: !values['no-books'],
            includeHidden: !!values.private,
            onProgress: (phase, done, total) => {
                const text = t.phase[phase]
                if (text) status(typeof text === 'function' ? text(done ?? 0, total ?? 0) : text)
            },
        })
    } finally {
        status(null)
    }
    if (result.cloudEmpty) {
        ctx.out(t.syncCloudEmpty)
        return 0
    }
    ctx.out(t.syncDone(result))
    for (const { book, error } of result.failed) ctx.err(t.failedBook(book.title, error.message))
    if (result.missing.length) ctx.err(t.missingBooks(result.missing.length))
    return result.failed.length ? 1 : 0
}

async function list(ctx, values) {
    const { t } = ctx
    const account = (await loadConfig(ctx.env)).account
    if (!account) {
        ctx.err(t.notLoggedIn)
        return 1
    }
    const { library } = open(ctx, account)
    const { syncedAt, books } = await library.books()
    const visible = shelf(books, values.private)
    if (values.json) {
        ctx.out(JSON.stringify(visible.map(({ file, ...b }) => ({ ...b, file: b.downloaded ? file : null })), null, 2))
        return 0
    }
    if (syncedAt === null) {
        ctx.out(t.neverSynced)
        return 0
    }
    ctx.out(t.lastSync(new Date(syncedAt).toLocaleString(t.locale)))
    if (!visible.length) {
        ctx.out(t.emptyShelf)
    } else {
        const c = t.columns
        const rows = visible.map((b, i) => [
            String(i + 1),
            b.title,
            b.author,
            b.format,
            b.readAt === null ? '—' : `${Math.round(b.progress * 100)}%`,
            b.downloaded ? t.downloaded : t.cloudOnly,
        ])
        ctx.out('')
        ctx.out(renderTable([c.index, c.title, c.author, c.format, c.progress, c.state], rows, {
            maxWidth: ctx.stdout.columns || 100,
            flexible: [1, 2],
            rightAligned: [0, 4],
        }))
    }
    const unsupported = books.filter(b => !b.supported && (values.private || !b.hidden)).length
    const hidden = values.private ? 0 : books.filter(b => b.supported && b.hidden).length
    if (unsupported || hidden) ctx.out('')
    if (unsupported) ctx.out(t.unsupportedHidden(unsupported))
    if (hidden) ctx.out(t.privateHidden(hidden))
    return 0
}

async function logout(ctx, values) {
    await removeAccount(ctx.env)
    ctx.out(ctx.t.loggedOut)
    if (values.purge) {
        await removeData(ctx.env)
        ctx.out(ctx.t.purged)
    }
    return 0
}

// --- Helpers ---------------------------------------------------------------------------------

function report(ctx, e) {
    const { t } = ctx
    if (e instanceof SyncError) {
        ctx.err(describeSyncError(t, e))
        return 1
    }
    if (e?.code === 'LOCKED') {
        ctx.err(t.locked)
        return 1
    }
    ctx.err(ctx.env.ZENREAD_DEBUG ? e?.stack ?? String(e) : e?.message ?? String(e))
    return 1
}
