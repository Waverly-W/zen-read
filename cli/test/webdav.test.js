import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import path from 'node:path'
import { test } from 'node:test'
import { SyncError } from '../src/sync/errors.js'
import { RequestPolicy } from '../src/transport/policy.js'
import { WebDavTransport, baseUrl } from '../src/transport/webdav.js'
import { startFakeWebDav } from './fake-webdav.js'
import { sha256, tempDir } from './helpers.js'

async function setup(t, options = {}) {
    const server = await startFakeWebDav(options)
    t.after(() => server.close())
    const transport = new WebDavTransport({ url: server.url, username: server.user, password: server.pass, ...options.transport })
    return { server, transport }
}

test('base URL validation', () => {
    assert.equal(baseUrl('https://dav.example.com/dav').href, 'https://dav.example.com/dav/')
    for (const bad of ['ftp://x/', 'https://u:p@x/', 'https://x/?a=1', 'https://x/#f', 'not a url']) {
        assert.throws(() => baseUrl(bad), e => e instanceof SyncError && e.kind === 'config', bad)
    }
})

test('atomic write through a temporary name, then list, stat, read and delete', async t => {
    const { server, transport } = await setup(t, { mount: '/我的 云盘/' })
    await transport.write('ZenRead/v1/log/a.json', Buffer.from('{"x":1}'))
    assert.deepEqual(server.list(''), ['ZenRead/v1/log/a.json'])
    assert.ok(server.requests.some(r => r.startsWith('MOVE ZenRead/v1/log/.zenread-')), 'uploads go through MOVE')

    const listing = await transport.list('ZenRead/v1')
    assert.deepEqual(listing.map(e => [e.name, e.isDirectory]), [['log', true]])
    const [file] = await transport.list('ZenRead/v1/log')
    assert.equal(file.name, 'a.json')
    assert.equal(file.size, 7)
    assert.ok(file.modifiedAt > 0)
    assert.equal((await transport.stat('ZenRead/v1/log/a.json')).size, 7)
    assert.equal((await transport.read('ZenRead/v1/log/a.json')).toString(), '{"x":1}')
    assert.equal(await transport.read('ZenRead/v1/log/missing.json'), null)
    assert.equal(await transport.list('nope'), null)
    assert.equal(await transport.stat('nope'), null)
    await transport.delete('ZenRead/v1/log/a.json')
    await transport.delete('ZenRead/v1/log/a.json') // already gone is fine
    assert.deepEqual(server.list(''), [])
})

test('servers without MOVE get a direct PUT, and no temporary file is left', async t => {
    const { server, transport } = await setup(t, { move: false })
    await transport.write('a/b.json', Buffer.from('1'))
    await transport.write('a/c.json', Buffer.from('2'))
    assert.deepEqual(server.list(''), ['a/b.json', 'a/c.json'])
    assert.equal(server.requests.filter(r => r.startsWith('MOVE')).length, 1, 'MOVE is tried once per process')
})

test('Digest authentication', async t => {
    const { server, transport } = await setup(t, { auth: 'digest' })
    await transport.write('x.txt', Buffer.from('hi'))
    assert.equal((await transport.read('x.txt')).toString(), 'hi')
    assert.equal(server.get('x.txt').toString(), 'hi')
})

test('wrong password is unauthorized, and no credential appears in the error', async t => {
    const server = await startFakeWebDav()
    t.after(() => server.close())
    const transport = new WebDavTransport({ url: server.url, username: 'reader', password: 'hunter2-wrong' })
    await assert.rejects(transport.list(''), e => {
        assert.equal(e.kind, 'unauthorized')
        assert.ok(!JSON.stringify({ m: e.message, s: e.stack }).includes('hunter2'))
        return true
    })
})

test('listings follow Link pages and absolute hrefs', async t => {
    const { server, transport } = await setup(t, { pageSize: 2, absoluteHrefs: true })
    for (let i = 0; i < 5; i++) server.put(`log/${i}.json`, String(i))
    const names = (await transport.list('log')).map(e => e.name).sort()
    assert.deepEqual(names, ['0.json', '1.json', '2.json', '3.json', '4.json'])
})

test('a same-origin redirect that only changes the trailing slash is followed; others are refused', async t => {
    const { server, transport } = await setup(t)
    server.put('log/a.json', '1')
    let redirected = false
    server.intercept = (req, rel) => {
        if (redirected || req.method !== 'PROPFIND' || rel !== 'log') return undefined
        redirected = true
        return { status: 301, headers: { Location: '/dav/log' } }
    }
    assert.deepEqual((await transport.list('log')).map(e => e.name), ['a.json'])
    assert.ok(redirected)
    server.intercept = (req, rel) => (req.method === 'PROPFIND' && rel === 'log'
        ? { status: 301, headers: { Location: 'http://evil.example/dav/log/' } } : undefined)
    await assert.rejects(transport.list('log'), e => e.kind === 'http' && /elsewhere/.test(e.message))
})

test('429/503 trip a cooldown that blocks the next request without sending it', async t => {
    let now = 1_000_000
    const saved = {}
    const policy = new RequestPolicy({ now: () => now, state: { load: () => saved.value ?? {}, save: v => { saved.value = v } } })
    const { server, transport } = await setup(t, { transport: { policy } })
    server.intercept = () => ({ status: 503, headers: { 'Retry-After': '120' } })
    await assert.rejects(transport.read('a'), e => e.kind === 'rateLimited' && e.retryAfterMs === 120_000)
    server.intercept = null
    const sent = server.requests.length
    await assert.rejects(transport.read('a'), e => e.kind === 'rateLimited')
    assert.equal(server.requests.length, sent, 'nothing was sent during the cooldown')
    // The cooldown is persisted for the next process.
    assert.equal(new RequestPolicy({ now: () => now, state: { load: () => saved.value } }).cooldownRemaining(), 120_000)
    now += 121_000
    assert.equal(await transport.read('a'), null)
})

test('Jianguoyun keeps a local request budget', () => {
    let now = 0
    const policy = new RequestPolicy({ jianguoyun: true, requestLimit: 3, now: () => now })
    policy.beforeRequest(); policy.beforeRequest(); policy.beforeRequest()
    assert.throws(() => policy.beforeRequest(), e => e.kind === 'rateLimited')
    now += 30 * 60_000 + 1
    policy.beforeRequest()
})

test('download streams to a file and reports its SHA-256', async t => {
    const { server, transport } = await setup(t)
    server.put('books/x.epub', 'epub bytes')
    const dir = await tempDir(t)
    const target = path.join(dir, 'x.epub')
    const got = await transport.download('books/x.epub', target)
    assert.equal(got.size, 10)
    assert.equal(got.sha256, sha256('epub bytes'))
    assert.equal(await readFile(target, 'utf8'), 'epub bytes')
    assert.equal(await transport.download('books/none.epub', target), null)
})

test('unsafe paths are refused before any request', async t => {
    const { server, transport } = await setup(t)
    for (const bad of ['../x', 'a//b', 'a\\b', 'a/./b']) {
        await assert.rejects(transport.read(bad), e => e.kind === 'protocol', bad)
    }
    assert.equal(server.requests.length, 0)
})
