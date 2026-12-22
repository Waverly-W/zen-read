import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { EventEmitter } from 'node:events'
import { readFile, stat } from 'node:fs/promises'
import path from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import stringWidth from 'string-width'
import { main } from '../src/cli.js'
import { shellIdentity } from '../src/reader/disguise.js'
import { startFakeWebDav } from './fake-webdav.js'
import { QIANZIWEN, bookRecord, cloudRecords, makeEpub, progress, putBook, putManifest, putSegment, tempDir } from './helpers.js'

const BIN = fileURLToPath(new URL('../bin/zenread.js', import.meta.url))

const sink = (columns = 100) => {
    const chunks = []
    return { columns, isTTY: false, write: s => { chunks.push(s) }, get text() { return chunks.join('') } }
}

async function run(args, env, columns = 100) {
    const stdout = sink(columns)
    const stderr = sink()
    const code = await main(args, { env, stdout, stderr, stdin: { isTTY: false } })
    return { code, out: stdout.text, err: stderr.text }
}

async function setup(t, lang = 'zh_CN.UTF-8') {
    const server = await startFakeWebDav()
    t.after(() => server.close())
    const home = await tempDir(t)
    return { server, home, env: { ZENREAD_HOME: home, LANG: lang } }
}

function seed(server) {
    putManifest(server)
    const a = putBook(server, 'book a')
    const b = putBook(server, 'book b')
    const c = putBook(server, 'comic', 'cbz')
    putSegment(server, [
        bookRecord(a, '一本书名特别特别特别特别特别长的中文小说，用来测试截断', { updatedAt: 10 }),
        bookRecord(b, 'Second', { author: 'Someone', updatedAt: 11 }),
        bookRecord(c, 'Comic', { format: 'CBZ', updatedAt: 12 }),
        progress(b, 'epubcfi(/6/2!/4/2/1:0)', 0.25, 50),
    ])
    return { a, b }
}

test('login, sync, ls, logout', async t => {
    const { server, home, env } = await setup(t)
    const { a } = seed(server)

    const login = await run(['login', server.url, '-u', server.user], { ...env, ZENREAD_PASSWORD: server.pass })
    assert.equal(login.code, 0, login.err)
    assert.match(login.out, /已登录 WebDAV · 127\.0\.0\.1/)
    assert.match(login.out, /同步完成：云端 4 条记录，上传 0 条，下载 2 本书/)
    assert.deepEqual(server.list('ZenRead/v1/.probe'), [], 'the probe file is removed')

    // A password from the environment is not saved.
    const config = JSON.parse(await readFile(path.join(home, 'config.json'), 'utf8'))
    assert.equal(config.account.password, undefined)
    assert.match(config.device, /^[0-9a-f-]{36}$/)
    if (process.platform !== 'win32') assert.equal((await stat(path.join(home, 'config.json'))).mode & 0o777, 0o600)

    const ls = await run(['ls'], env, 60)
    assert.equal(ls.code, 0)
    const lines = ls.out.split('\n')
    assert.match(lines[0], /^上次同步：\d{4}\/\d{1,2}\/\d{1,2}/)
    assert.match(ls.out, /1\s+Second\s+Someone\s+EPUB\s+25%\s+已下载/)
    assert.match(ls.out, /2\s+一本书名.*…\s+某某\s+EPUB\s+—\s+已下载/)
    assert.ok(lines.every(l => stringWidth(l) <= 60), 'fits the terminal, counting CJK as two cells')
    assert.match(ls.out, /另有 1 本 PDF \/ 漫画，只能在 App 中阅读/)
    assert.doesNotMatch(ls.out, /Comic/)

    const json = JSON.parse((await run(['ls', '--json'], env)).out)
    assert.equal(json.length, 2)
    assert.equal(json[1].id, a)
    assert.equal(json[1].downloaded, true)
    assert.ok(json[1].file.startsWith(home))

    // Without the password in the environment, a non-interactive sync explains what is needed.
    const noPassword = await run(['sync'], env)
    assert.equal(noPassword.code, 1)
    assert.match(noPassword.err, /ZENREAD_PASSWORD/)

    const sync = await run(['sync', '--no-books'], { ...env, ZENREAD_PASSWORD: server.pass })
    assert.equal(sync.code, 0, sync.err)

    const logout = await run(['logout', '--purge'], env)
    assert.equal(logout.code, 0)
    assert.match((await run(['ls'], env)).err, /还没有登录/)
})

test('errors are explained without a stack trace, in English when the locale is English', async t => {
    const { server, env } = await setup(t, 'en_US.UTF-8')
    const wrong = await run(['login', server.url, '-u', server.user], { ...env, ZENREAD_PASSWORD: 'nope' })
    assert.equal(wrong.code, 1)
    assert.equal(wrong.err.trim().split('\n').at(-1), 'Wrong user name or password.')

    const bad = await run(['login', 'ftp://example.com/'], { ...env, ZENREAD_PASSWORD: 'x' })
    assert.equal(bad.code, 1)
    assert.match(bad.err, /Invalid settings: Enter an http/)

    const empty = await run(['login', server.url, '-u', server.user], { ...env, ZENREAD_PASSWORD: server.pass })
    assert.equal(empty.code, 0)
    assert.match(empty.out, /no Zen Read data yet/)

    assert.equal((await run(['frobnicate'], env)).code, 2)
    assert.equal((await run(['--bogus'], env)).code, 2)
})

test('the installed binary runs', async t => {
    const home = await tempDir(t)
    const { code, out } = await new Promise((resolve, reject) => {
        const child = spawn(process.execPath, [BIN, '--version'], { env: { ...process.env, ZENREAD_HOME: home } })
        let out = ''
        child.stdout.on('data', d => { out += d })
        child.on('error', reject)
        child.on('close', code => resolve({ code, out }))
    })
    assert.equal(code, 0)
    assert.match(out.trim(), /^\d+\.\d+\.\d+$/)
})

// --- read and config ---------------------------------------------------------------------------

function fakeTty({ columns = 60, rows = 16 } = {}) {
    const stdin = new EventEmitter()
    Object.assign(stdin, { isTTY: true, isRaw: false, setRawMode(v) { this.isRaw = v }, setEncoding() {}, pause() {}, resume() { this.emit('resumed') } })
    const stdout = new EventEmitter()
    const chunks = []
    Object.assign(stdout, { isTTY: true, columns, rows, write: s => { chunks.push(s) } })
    Object.defineProperty(stdout, 'text', { get: () => chunks.join('') })
    const type = keys => stdin.once('resumed', () => {
        let i = 0
        const next = () => { if (i < keys.length) { stdin.emit('data', keys[i++]); setTimeout(next, 5) } }
        setImmediate(next)
    })
    return { stdin, stdout, type }
}

async function readerSetup(t) {
    const { server, home, env } = await setup(t)
    putManifest(server)
    const bytes = await makeEpub([
        ['第一章', Array.from({ length: 8 }, (_, i) => `<p>${i}：${QIANZIWEN}</p>`).join('')],
        ['第二章', Array.from({ length: 8 }, (_, i) => `<p>${i}：${QIANZIWEN}</p>`).join('')],
    ])
    const id = putBook(server, bytes)
    putSegment(server, [bookRecord(id, '样例书', { updatedAt: 10 }), progress(id, 'epubcfi(/6/4!/4/6/1:3)', 0.6, 20)])
    const env2 = { ...env, ZENREAD_PASSWORD: server.pass }
    assert.equal((await run(['login', server.url, '-u', server.user, '--no-sync'], env2)).code, 0)
    return { server, home, env: env2, id }
}

test('read: opens at the cloud position, turns a page, saves and syncs the new position', async t => {
    const { server, home, env, id } = await readerSetup(t)
    const tty = fakeTty()
    tty.type([' ', '-', 'q'])
    const stderr = sink()
    const code = await main(['read'], { env, stdout: tty.stdout, stderr, stdin: tty.stdin })
    assert.equal(code, 0, stderr.text)
    const screen = tty.stdout.text
    assert.match(screen, /样例书 · 第二章/, 'opened in chapter two, where the app left off')
    assert.match(screen, /阅读进度 \d+\.\d% 已同步/)
    assert.equal(tty.stdin.isRaw, false)

    const config = JSON.parse(await readFile(path.join(home, 'config.json'), 'utf8'))
    assert.equal(config.reader.lines, 13, 'rows 16 → 14 lines, one page turn, then one fewer')
    assert.equal(config.account.password, undefined, 'the environment password is not written')
    const mine = cloudRecords(server).filter(r => r.device === config.device)
    assert.equal(mine.length, 1)
    assert.equal(mine[0].kind, 'progress')
    assert.equal(mine[0].id, id)
    assert.match(mine[0].data.location, /^epubcfi\(\/6\/4!\/4\/\d+\/1:\d+\)$/)
    assert.notEqual(mine[0].data.location, 'epubcfi(/6/4!/4/6/1:3)')

    // Opening and leaving without moving writes nothing.
    const again = fakeTty()
    again.type(['q'])
    assert.equal(await main(['read', '1'], { env, stdout: again.stdout, stderr: sink(), stdin: again.stdin }), 0)
    assert.equal(cloudRecords(server).filter(r => r.device === config.device).length, 1)
    assert.doesNotMatch(again.stdout.text, /阅读进度/)
})

test('read --offline keeps the position here, and --lines applies to one session only', async t => {
    const { server, home, env } = await readerSetup(t)
    assert.equal((await run(['sync'], env)).code, 0)
    const segments = server.list('ZenRead/v1/log/').length
    const tty = fakeTty()
    tty.type([' ', 'q'])
    const code = await main(['read', '样例', '--offline', '--lines', '5'], { env, stdout: tty.stdout, stderr: sink(), stdin: tty.stdin })
    assert.equal(code, 0)
    assert.match(tty.stdout.text, /已保存在本机，下次 zenread sync 时上传/)
    assert.equal(server.list('ZenRead/v1/log/').length, segments, 'nothing uploaded')
    const config = JSON.parse(await readFile(path.join(home, 'config.json'), 'utf8'))
    assert.equal(config.reader, undefined, '--lines is not saved')
    assert.equal((await run(['sync', '--no-books'], env)).code, 0)
    assert.equal(server.list('ZenRead/v1/log/').length, segments + 1, 'uploaded on the next sync')
})

test('read explains what it cannot do', async t => {
    const { env } = await readerSetup(t)
    const tty = () => { const f = fakeTty(); return { stdout: f.stdout, stdin: f.stdin } }
    const notTty = await run(['read'], env)
    assert.equal(notTty.code, 1)
    assert.match(notTty.err, /需要在终端里运行/)
    let err = sink()
    assert.equal(await main(['read', '--offline'], { env, ...tty(), stderr: err }), 1)
    assert.match(err.text, /书架上没有/)
    assert.equal((await run(['sync', '--no-books'], env)).code, 0)
    err = sink()
    assert.equal(await main(['read', '--offline'], { env, ...tty(), stderr: err }), 1)
    assert.match(err.text, /还没有下载/)
    err = sink()
    assert.equal(await main(['read', '不存在的书'], { env, ...tty(), stderr: err }), 1)
    assert.match(err.text, /没有找到「不存在的书」/)
    err = sink()
    assert.equal(await main(['read', '--lines', '0'], { env, ...tty(), stderr: err }), 2)
})

test('config shows and changes the reading settings', async t => {
    const { home, env } = await setup(t)
    assert.match((await run(['config'], env)).out, /lines（每页行数）：auto/)
    assert.equal((await run(['config', 'lines', '30'], env)).code, 0)
    assert.equal((await run(['config', 'width', '70'], env)).code, 0)
    assert.equal((await run(['config', 'lines'], env)).out.trim(), '30')
    assert.match((await run(['config'], env)).out, /lines（每页行数）：30\nwidth（每行宽度）：70/)
    assert.equal((await run(['config', 'lines', 'auto'], env)).code, 0)
    assert.equal(JSON.parse(await readFile(path.join(home, 'config.json'), 'utf8')).reader.lines, null)
    assert.equal((await run(['config', 'lines', '9999'], env)).code, 2)
    assert.equal((await run(['config', 'lines', 'abc'], env)).code, 2)
    assert.equal((await run(['config', 'colour', 'red'], env)).code, 2)
    assert.match((await run(['config'], env)).out, /disguise（伪装成命令行）：off/)
    assert.equal((await run(['config', 'disguise', 'on'], env)).code, 0)
    assert.equal((await run(['config', 'disguise'], env)).out.trim(), 'on')
    assert.equal(JSON.parse(await readFile(path.join(home, 'config.json'), 'utf8')).reader.disguise, true)
    assert.equal((await run(['config', 'disguise', 'maybe'], env)).code, 2)
    assert.equal((await run(['config', 'disguise', 'constructor'], env)).code, 2)
    assert.equal((await run(['config', 'disguise', 'off'], env)).code, 0)
    assert.equal((await run(['config', 'disguise'], env)).out.trim(), 'off')
})

test('read --disguise looks like a shell and prints nothing about the book when leaving', async t => {
    const { server, env } = await readerSetup(t)
    const shell = shellIdentity(env)
    // Keep the asserted command prefix visible with a real, potentially long checkout path.
    const columns = stringWidth(`${shell.user}@${shell.host}:${shell.cwd}$ sed -n '`) + 1
    const tty = fakeTty({ columns })
    tty.type(['b', 'q', '\x03'])
    const stderr = sink()
    const code = await main(['read', '--disguise'], { env, stdout: tty.stdout, stderr, stdin: tty.stdin })
    assert.equal(code, 0, stderr.text)
    assert.match(tty.stdout.text, /\$ sed -n '/)
    assert.doesNotMatch(tty.stdout.text, /样例书|阅读进度/)
    assert.equal(cloudRecords(server).filter(r => r.kind === 'progress' && r.device !== 'phone').length, 1, 'the position is still saved and synced')
})
