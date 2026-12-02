// Shared by the commands: opening the saved account, asking for its password, status lines
// and error text.
import { loadConfig, paths } from './config.js'
import { Library } from './library.js'
import { askHidden } from './prompt.js'
import { RequestPolicy, isJianguoyun } from './transport/policy.js'
import { WebDavTransport, baseUrl, webdavIdentity } from './transport/webdav.js'

export function open(ctx, account) {
    const probe = baseUrl(account.url)
    const library = new Library({ dataDir: paths(ctx.env).dataDir, identity: webdavIdentity(probe, account.username) })
    const policy = new RequestPolicy({ jianguoyun: isJianguoyun(probe), state: library.policyState() })
    const transport = new WebDavTransport({ ...account, policy, fetch: ctx.fetch })
    return { transport, library }
}

/** The saved account with its password (asked for on a TTY when not saved); null after explaining why not. */
export async function requireAccount(ctx) {
    const { t, env, stdin } = ctx
    const account = (await loadConfig(env)).account
    if (!account) {
        ctx.err(t.notLoggedIn)
        return null
    }
    if (account.password === undefined) {
        if (!stdin.isTTY) {
            ctx.err(t.passwordRequired)
            return null
        }
        return { ...account, password: await askHidden(t.promptPassword, { input: stdin, output: ctx.stderr }) }
    }
    return account
}

/** One self-replacing status line on a TTY; nothing otherwise. `null` clears it. */
export function statusLine(stream) {
    if (!stream.isTTY) return () => {}
    let shown = false
    return text => {
        if (text === null) {
            if (shown) stream.write('\r\x1b[K')
            shown = false
            return
        }
        stream.write(`\r\x1b[K${text}`)
        shown = true
    }
}

/** User-facing text for a SyncError. */
export function describeSyncError(t, e) {
    const describe = t.error[e.kind] ?? (m => m)
    return describe(e.kind === 'rateLimited' ? e.retryAfterMs ?? 60_000 : e.message)
}
