// Disguise mode: the reading screen looks like a shell session (prompts, commands and
// their output), and the page is the output of one `sed -n` command among them. Hiding
// swaps that output for more fake output, so only commands are left on screen.
//
// Everything here is deterministic for a given seed, so redrawing the same page shows the
// same screen; only the clock in the right prompt moves.
import os from 'node:os'
import path from 'node:path'
import { cellWidth } from '../book/layout.js'

const RESET = '\x1b[0m'
const paint = (code, s) => `\x1b[${code}m${s}${RESET}`
const green = s => paint('32', s)
const red = s => paint('31', s)
const yellow = s => paint('33', s)
const blue = s => paint('1;34', s)
const cyan = s => paint('36', s)
const dim = s => paint('2', s)

/** User, host and working directory for the prompt, as the user's own shell shows them. */
export function shellIdentity(env = process.env) {
    let user = env.USER || env.USERNAME || env.LOGNAME
    try { user ||= os.userInfo().username } catch { /* no passwd entry */ }
    const host = (os.hostname() || 'localhost').split('.')[0]
    const home = os.homedir()
    let cwd = process.cwd()
    if (home && (cwd === home || cwd.startsWith(home + path.sep))) cwd = `~${cwd.slice(home.length)}`
    return { user: user || 'user', host, cwd: cwd.replaceAll('\\', '/') }
}

/** Lines per page in disguise: the setting, else what leaves a third of the screen to fake output. */
export function disguisePageLines(rows, setting) {
    const room = Math.max(1, rows - 2)
    if (setting) return Math.min(setting, room)
    return Math.max(1, room - Math.min(10, Math.floor(rows / 3)))
}

// --- Random but repeatable -----------------------------------------------------------------

function random(seed) {
    let a = seed >>> 0
    return () => {
        a = (a + 0x6d2b79f5) | 0
        let t = Math.imul(a ^ (a >>> 15), 1 | a)
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296
    }
}
const mix = (...values) => values.reduce((h, v) => Math.imul(h ^ (v >>> 0), 0x01000193) >>> 0, 0x811c9dc5)
const int = (r, lo, hi) => lo + Math.floor(r() * (hi - lo + 1))
const pick = (r, list) => list[Math.floor(r() * list.length)]
const hex = (r, n) => Array.from({ length: n }, () => '0123456789abcdef'[int(r, 0, 15)]).join('')
const two = n => String(n).padStart(2, '0')
const clock = d => `${two(d.getHours())}:${two(d.getMinutes())}`

// --- Fake commands -------------------------------------------------------------------------

const SOURCES = ['src/server.ts', 'src/routes/orders.ts', 'src/db/pool.ts', 'src/utils/retry.ts', 'src/jobs/sync.ts',
    'src/config.ts', 'test/orders.test.ts', 'test/retry.test.ts', 'package.json', 'docker-compose.yml']
const COMMITS = ['fix: retry on connection reset', 'feat: paginate the order list', 'chore: bump dependencies',
    'refactor: extract pool config', 'test: cover the timeout path', 'fix: handle an empty payload',
    'docs: update deploy notes', 'perf: cache user lookups', 'feat: export a metrics endpoint',
    'fix: race in the job scheduler', 'ci: run tests on node 24', 'refactor: split order service']
const SERVICES = ['api', 'worker', 'scheduler', 'gateway', 'auth', 'billing', 'search', 'notifier']
const DOCS = ['docs/design.md', 'docs/notes.md', 'docs/rfc-0042.md', 'notes/meeting.md', 'docs/runbook.md',
    'docs/architecture.md', 'notes/todo.md', 'docs/migration.md']
const SRC_ENTRIES = ['app.ts', 'config.ts', 'db', 'errors.ts', 'index.ts', 'jobs', 'logger.ts', 'middleware',
    'routes', 'server.ts', 'types.ts', 'utils', 'metrics.ts', 'queue.ts']
const BRANCHES = ['main', 'develop', 'feature/order-export', 'fix/pool-timeout']

function logLine(r, time) {
    const ms = int(r, 3, 480)
    const message = pick(r, [
        `GET /api/orders?page=${int(r, 1, 40)} 200 ${ms}ms`,
        `POST /api/orders 201 ${ms}ms`,
        `GET /api/users/${int(r, 1000, 99999)} 200 ${ms}ms`,
        `GET /health 200 ${int(r, 1, 4)}ms`,
        `job sync.orders finished in ${ms * 7}ms`,
        `cache hit ratio 0.${int(r, 70, 99)}`,
        `pool size=${int(r, 8, 20)} idle=${int(r, 0, 8)} waiting=0`,
        `flushed ${int(r, 20, 400)} metrics`,
        `retrying billing request (attempt ${int(r, 1, 2)}/3)`,
        `session refreshed for user ${int(r, 1000, 99999)}`,
    ])
    const level = message.startsWith('retrying') ? yellow('WARN ') : green('INFO ')
    const stamp = `${time.getFullYear()}-${two(time.getMonth() + 1)}-${two(time.getDate())} ${clock(time)}:${two(time.getSeconds())}.${String(time.getMilliseconds()).padStart(3, '0')}`
    return `${dim(stamp)} ${level} ${cyan(`[${pick(r, SERVICES)}]`)} ${message}`
}

// Commands whose output can be any number of lines (n ≥ 1): used where the page was.
const SIZED = [
    (r, ctx, n) => {
        const gaps = Array.from({ length: n }, () => int(r, 150, 4000))
        let t = ctx.now.getTime() - gaps.reduce((x, y) => x + y, 0)
        return { cmd: `tail -n ${n} logs/app.log`, out: gaps.map(gap => logLine(r, new Date(t += gap))) }
    },
    (r, ctx, n) => ({
        cmd: `git log --oneline -n ${n}`,
        out: Array.from({ length: n }, (_, i) =>
            `${yellow(hex(r, 7))} ${i === 0 ? `${yellow('(')}${cyan('HEAD -> ')}${green(ctx.branch)}${yellow(')')} ` : ''}${pick(r, COMMITS)}`),
    }),
    (r, ctx, n) => n < 2 ? null : {
        cmd: 'kubectl get pods -n staging',
        out: ['NAME                               READY   STATUS    RESTARTS   AGE',
            ...Array.from({ length: n - 1 }, () => {
                const name = `${pick(r, SERVICES)}-${hex(r, 9)}-${hex(r, 5)}`
                return `${name.padEnd(35)}1/1     Running   ${String(int(r, 0, 2)).padEnd(11)}${int(r, 1, 9)}d${int(r, 0, 23)}h`
            })],
    },
    (r, ctx, n) => {
        if (n < 2 || n - 3 > SRC_ENTRIES.length) return null
        const names = [...SRC_ENTRIES].sort(() => r() - 0.5).slice(0, n - 3).sort()
        const entry = name => {
            const dir = !name.includes('.') || name === '.' || name === '..'
            // Modified some time in the last few weeks, during working hours.
            const d = new Date(ctx.now.getTime() - int(r, 0, 40) * 86400000)
            const date = `${d.toLocaleString('en', { month: 'short' })} ${String(d.getDate()).padStart(2)} ${two(int(r, 9, 19))}:${two(int(r, 0, 59))}`
            return `${dir ? 'drwxr-xr-x' : '-rw-r--r--'} ${dir ? int(r, 2, 6) : 1} ${ctx.user} ${ctx.user} ${String(dir ? 4096 : int(r, 300, 18000)).padStart(6)} ${date} ${dir ? blue(name) : name}`
        }
        return { cmd: 'ls -la src', out: [`total ${int(r, 40, 300)}`, ...['.', '..', ...names].slice(0, n - 1).map(entry)] }
    },
]

// Commands with output of their own length: the scrollback above.
const FREE = [
    (r, ctx) => {
        const files = Array.from({ length: int(r, 1, 3) }, () => pick(r, SOURCES))
        return {
            cmd: 'git status',
            out: [`On branch ${ctx.branch}`, `Your branch is up to date with 'origin/${ctx.branch}'.`, '',
                'Changes not staged for commit:', '  (use "git add <file>..." to update what will be committed)',
                ...[...new Set(files)].map(f => red(`        modified:   ${f}`)), '',
                'no changes added to commit (use "git add" and/or "git commit -a")'],
        }
    },
    (r, ctx) => SIZED[1](r, ctx, int(r, 3, 6)),
    (r, ctx) => SIZED[0](r, ctx, int(r, 3, 7)),
    (r, ctx) => SIZED[2](r, ctx, int(r, 3, 6)),
    (r, ctx) => SIZED[3](r, ctx, int(r, 4, 8)),
    (r) => {
        const files = [...new Set(Array.from({ length: int(r, 3, 5) }, () => pick(r, SOURCES.filter(f => f.startsWith('test/') || f.startsWith('src/')))))]
        const tests = files.map(() => int(r, 3, 24))
        const total = tests.reduce((a, b) => a + b, 0)
        return {
            cmd: 'npm test',
            out: ['', '> app@1.4.2 test', '> vitest run', '',
                ...files.map((f, i) => ` ${green('✓')} ${f.replace(/^src\//, 'test/').replace(/\.ts$/, '.test.ts').replace('.test.test', '.test')} (${tests[i]} tests) ${int(r, 8, 240)}ms`),
                '', ` Test Files  ${green(`${files.length} passed`)} (${files.length})`, `      Tests  ${green(`${total} passed`)} (${total})`,
                `   Duration  ${int(r, 1, 4)}.${int(r, 10, 99)}s`],
        }
    },
    (r) => ({
        cmd: 'df -h',
        out: ['Filesystem      Size  Used Avail Use% Mounted on',
            `/dev/nvme0n1p3  476G  ${int(r, 120, 300)}G  ${int(r, 100, 300)}G  ${int(r, 30, 70)}% /`,
            'tmpfs            16G  2.1M   16G   1% /run',
            `/dev/nvme0n1p1  1022M  ${int(r, 40, 90)}M  ${int(r, 900, 980)}M   ${int(r, 4, 9)}% /boot/efi`],
    }),
    (r) => ({
        cmd: 'curl -s localhost:8080/health | jq',
        out: ['{', `  ${blue('"status"')}: ${green('"ok"')},`, `  ${blue('"uptime"')}: ${int(r, 1000, 900000)},`,
            `  ${blue('"db"')}: ${green('"connected"')},`, `  ${blue('"queue"')}: { ${blue('"pending"')}: ${int(r, 0, 40)}, ${blue('"failed"')}: 0 },`,
            `  ${blue('"version"')}: ${green(`"1.4.${int(r, 0, 9)}"`)}`, '}'],
    }),
    (r) => ({
        cmd: 'docker ps --format "table {{.Names}}\\t{{.Status}}"',
        out: ['NAMES            STATUS', ...Array.from({ length: int(r, 2, 4) }, () =>
            `${`${pick(r, ['postgres', 'redis', 'nginx', 'rabbitmq', 'minio'])}-1`.padEnd(17)}Up ${int(r, 2, 40)} hours`)],
    }),
]

function prompt(ctx, cmd = '') {
    return `${paint('1;32', `${ctx.user}@${ctx.host}`)}:${blue(ctx.cwd)}$ ${cmd}`
}
const plainPromptWidth = ctx => textWidth(`${ctx.user}@${ctx.host}:${ctx.cwd}$ `)

function sizedBlock(r, ctx, n) {
    for (;;) {
        const block = pick(r, SIZED)(r, ctx, n)
        if (block) return [prompt(ctx, block.cmd), ...block.out]
    }
}

/** The last `count` lines of a run of fake commands. */
function scrollback(r, ctx, count) {
    if (count <= 0) return []
    const lines = []
    let previous = null
    while (lines.length < count + 1) {
        let make
        do make = pick(r, FREE)
        while (make === previous && FREE.length > 1)
        previous = make
        const block = make(r, ctx)
        lines.push(prompt(ctx, block.cmd), ...block.out)
    }
    return lines.slice(-count)
}

// --- Width ---------------------------------------------------------------------------------

/** Display width, skipping ANSI escapes. */
function textWidth(s) {
    let w = 0
    for (const ch of s.replace(/\x1b\[[0-9;]*m/g, '')) w += cellWidth(ch.codePointAt(0))
    return w
}

/** `s` cut to `columns` cells, keeping escapes intact. */
function fit(s, columns) {
    let w = 0
    let out = ''
    for (let i = 0; i < s.length;) {
        const esc = /^\x1b\[[0-9;]*m/.exec(s.slice(i))
        if (esc) {
            out += esc[0]
            i += esc[0].length
            continue
        }
        const ch = String.fromCodePoint(s.codePointAt(i))
        const cw = cellWidth(ch.codePointAt(0))
        if (w + cw > columns) return `${out}${RESET}`
        out += ch
        w += cw
        i += ch.length
    }
    return out
}

// --- Screen --------------------------------------------------------------------------------

/**
 * One disguised screen, exactly `rows` lines, and where the cursor goes (1-based).
 *
 * @param {{page: {text: string}[], first: number, section: number, columns: number, rows: number,
 *          percent: number, hidden: boolean, shell: {user: string, host: string, cwd: string},
 *          now?: Date, seed?: number}} frame
 *   `page` is the lines on screen, `first` the number of the first one in its section.
 */
export function renderDisguise({ page, first, section, columns, rows, percent, hidden, shell, now = new Date(), seed = 0 }) {
    const ctx = { ...shell, now, branch: pick(random(mix(seed, 7)), BRANCHES) }
    const shown = Math.min(page.length, Math.max(0, rows - 2))
    let block = []
    if (shown > 0) {
        block = hidden
            ? sizedBlock(random(mix(seed, section, first, shown, 1)), ctx, shown)
            : [prompt(ctx, `sed -n '${first + 1},${first + shown}p' ${pick(random(mix(seed, section, 2)), DOCS)}`),
                ...page.slice(0, shown).map(line => line.text)]
    }
    // The scrollback stays the same while reading one chapter at one page size.
    const above = scrollback(random(mix(seed, section, rows, shown, 3)), ctx, rows - 1 - block.length)
    const out = [...above, ...block].map(line => fit(line, columns))

    const left = prompt(ctx)
    const right = dim(`${Math.floor(percent)}% ${clock(now)}`)
    const leftWidth = plainPromptWidth(ctx)
    const rightWidth = textWidth(right)
    const gap = columns - leftWidth - rightWidth - 1
    out.push(gap >= 2 ? `${left}${' '.repeat(gap)}${right}` : fit(left, columns))
    return { lines: out, cursor: { row: rows, col: Math.min(columns, leftWidth + 1) } }
}
