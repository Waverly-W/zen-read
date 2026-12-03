import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { Library } from '../src/library.js'
import { SyncEngine } from '../src/sync/engine.js'
import { WebDavTransport } from '../src/transport/webdav.js'
import { startFakeWebDav } from './fake-webdav.js'
import { bookRecord, cloudRecords, progress, putBook, putManifest, putSegment, sha256, tempDir } from './helpers.js'

/** A cloud folder as the app leaves it: two EPUBs, a PDF, a private book, progress, an annotation. */
function appCloud(server) {
    putManifest(server)
    const ids = {
        epub: putBook(server, 'epub one'),
        mobi: putBook(server, 'mobi two', 'mobi'),
        pdf: putBook(server, 'pdf three', 'pdf'),
        secret: putBook(server, 'private four'),
        absent: 'f'.repeat(64), // a book whose file was never uploaded
    }
    putSegment(server, [
        bookRecord(ids.epub, '千字文', { updatedAt: 100 }),
        bookRecord(ids.mobi, 'Moby', { format: 'MOBI', updatedAt: 101 }),
        bookRecord(ids.pdf, 'Scan', { format: 'PDF', updatedAt: 102 }),
        bookRecord(ids.secret, '日记', { updatedAt: 103 }),
        bookRecord(ids.absent, 'Lost', { updatedAt: 104 }),
        { kind: 'bookhidden', id: ids.secret, updatedAt: 105, device: 'phone', deleted: false, data: { hidden: true } },
        progress(ids.epub, 'epubcfi(/6/4!/4/2/1:0)', 0.42, 200),
    ])
    putSegment(server, [
        { kind: 'annotation', id: 'note-1', updatedAt: 300, device: 'phone', deleted: false, data: { book: ids.epub, type: 'HIGHLIGHT', cfi: 'epubcfi(/6/4!/4/2,/1:0,/1:4)', text: '天地玄黄', chapter: '第一章', color: 'F6C945', position: 0.4, createdAt: 300 } },
        { kind: 'futurekind', id: 'z', updatedAt: 301, device: 'tablet', deleted: false, data: { anything: [1, 2] } },
    ], { device: 'tablet' })
    return ids
}

async function setup(t, { device = 'cli-device', clock } = {}) {
    const server = await startFakeWebDav()
    t.after(() => server.close())
    const dataDir = await tempDir(t)
    const engine = connect(server, dataDir, device, clock)
    return { server, dataDir, ...engine }
}

function connect(server, dataDir, device, clock) {
    const transport = new WebDavTransport({ url: server.url, username: server.user, password: server.pass })
    const library = new Library({ dataDir, identity: transport.identity })
    return { transport, library, engine: new SyncEngine({ transport, library, device, clock }) }
}

test('first sync mirrors the library and downloads the readable books only', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    const writesBefore = server.requests.filter(r => !/^(GET|PROPFIND)/.test(r)).length

    const result = await engine.sync()
    assert.equal(result.cloudEmpty, false)
    assert.equal(result.pushed, 0)
    assert.deepEqual(result.downloaded.map(b => b.title).sort(), ['Moby', '千字文'])
    assert.deepEqual(result.missing.map(b => b.title), ['Lost'])
    assert.equal(server.requests.filter(r => !/^(GET|PROPFIND)/.test(r)).length, writesBefore, 'nothing written to the cloud')

    const { books } = await library.books()
    const byTitle = Object.fromEntries(books.map(b => [b.title, b]))
    assert.equal(books[0].title, '千字文', 'most recently read first')
    assert.equal(byTitle['千字文'].progress, 0.42)
    assert.equal(byTitle['千字文'].location, 'epubcfi(/6/4!/4/2/1:0)')
    assert.equal(byTitle['千字文'].downloaded, true)
    assert.equal(await readFile(byTitle['千字文'].file, 'utf8'), 'epub one')
    assert.equal(byTitle.Scan.supported, false)
    assert.equal(byTitle.Scan.downloaded, false)
    assert.equal(byTitle['日记'].hidden, true)
    assert.equal(byTitle['日记'].downloaded, false, 'private books are not downloaded unless asked')

    const again = await engine.sync({ includeHidden: true })
    assert.deepEqual(again.downloaded.map(b => b.id), [ids.secret])
})

test('a reading position written here is published once, as an app-readable segment', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    await engine.sync({ downloadBooks: false })
    const segmentsBefore = server.list('ZenRead/v1/log/')

    await library.setProgress(ids.epub, { location: 'epubcfi(/6/6!/4/8/1:12)', progress: 0.58123 }, { device: 'cli-device', now: 1000 })
    assert.equal((await library.books()).books.find(b => b.id === ids.epub).progress, 0.5812, 'shown before syncing')

    const result = await engine.sync({ downloadBooks: false })
    assert.equal(result.pushed, 1)
    const added = server.list('ZenRead/v1/log/').filter(n => !segmentsBefore.includes(n))
    assert.equal(added.length, 1)
    const segment = JSON.parse(server.get(added[0]).toString())
    assert.deepEqual(Object.keys(segment), ['format', 'version', 'device', 'createdAt', 'records'])
    assert.equal(segment.format, 'zenread-sync-segment')
    assert.equal(segment.device, 'cli-device')
    assert.deepEqual(segment.records, [{
        kind: 'progress', id: ids.epub, updatedAt: 1000, device: 'cli-device', deleted: false,
        data: { location: 'epubcfi(/6/6!/4/8/1:12)', progress: 0.5812 },
    }], 'only what the CLI wrote')
    assert.equal(added[0], `ZenRead/v1/log/${sha256(server.get(added[0]))}.json`, 'content-addressed')

    assert.equal((await library.loadPending()).size, 0, 'pending is cleared once the cloud has it')
    const third = await engine.sync({ downloadBooks: false })
    assert.equal(third.pushed, 0)
    assert.deepEqual(server.list('ZenRead/v1/log/').length, segmentsBefore.length + 1)
})

test('a newer position from another device wins over an older local one', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    await engine.sync({ downloadBooks: false })
    await library.setProgress(ids.epub, { location: 'epubcfi(/6/6!/4/2/1:0)', progress: 0.5 }, { device: 'cli-device', now: 500 })
    putSegment(server, [progress(ids.epub, 'epubcfi(/6/10!/4/2/1:0)', 0.8, 900)])

    const result = await engine.sync({ downloadBooks: false })
    assert.equal(result.pushed, 0)
    const book = (await library.books()).books.find(b => b.id === ids.epub)
    assert.equal(book.progress, 0.8)
    assert.equal((await library.loadPending()).size, 0)
})

test('the CLI never republishes or rewrites records it did not write', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    await engine.sync({ downloadBooks: false })
    await library.setProgress(ids.mobi, { location: 'epubcfi(/6/2!/4/2/1:0)', progress: 0.1 }, { device: 'cli-device', now: 5000 })
    await engine.sync({ downloadBooks: false })
    const kinds = cloudRecords(server).filter(r => r.device === 'cli-device').map(r => r.kind)
    assert.deepEqual(kinds, ['progress'])
    const merged = (await library.loadState()).records
    assert.ok(merged.has('futurekind/z'), 'unknown kinds are mirrored')
    assert.ok(merged.has('annotation/note-1'))
})

test('a second CLI device sees the first one\'s position', async t => {
    const { server, library, engine } = await setup(t, { device: 'laptop' })
    const ids = appCloud(server)
    await engine.sync({ downloadBooks: false })
    await library.setProgress(ids.epub, { location: 'epubcfi(/6/8!/4/2/1:3)', progress: 0.66 }, { device: 'laptop' })
    await engine.sync({ downloadBooks: false })

    const other = connect(server, await tempDir(t), 'desktop')
    await other.engine.sync({ downloadBooks: false })
    const book = (await other.library.books()).books.find(b => b.id === ids.epub)
    assert.equal(book.location, 'epubcfi(/6/8!/4/2/1:3)')
    assert.equal(book.progress, 0.66)
})

test('an empty cloud folder is left alone', async t => {
    const { server, engine } = await setup(t)
    const result = await engine.sync()
    assert.equal(result.cloudEmpty, true)
    assert.deepEqual(server.list(''), [])
    assert.ok(server.requests.every(r => /^(GET|PROPFIND)/.test(r)))
})

test('cloud data from a newer app version is refused before anything is written', async t => {
    const { server, library, engine } = await setup(t)
    putManifest(server, 2)
    await library.setProgress('a'.repeat(64), { location: 'epubcfi(/6/2!/4/2/1:0)', progress: 0.1 }, { device: 'cli-device' })
    await assert.rejects(engine.sync(), e => e.kind === 'incompatible')
    assert.deepEqual(server.list(''), ['ZenRead/v1/manifest.json'])
})

test('a book file that does not match its id is skipped, not kept', async t => {
    const { server, library, engine } = await setup(t)
    putManifest(server)
    const id = 'e'.repeat(64)
    server.put(`ZenRead/v1/books/${id}.epub`, 'tampered')
    putSegment(server, [bookRecord(id, 'Bad')])
    const result = await engine.sync()
    assert.equal(result.failed.length, 1)
    assert.equal(result.failed[0].error.kind, 'protocol')
    const [book] = (await library.books()).books
    assert.equal(book.downloaded, false)
})

test('an incomplete segment blocks the sync until it is old enough to ignore', async t => {
    let now = Date.now()
    const { server, engine } = await setup(t, { clock: () => now })
    putManifest(server)
    putSegment(server, [bookRecord('a'.repeat(64), 'Fine')])
    server.put(`ZenRead/v1/log/${'0'.repeat(64)}.json`, '{"truncated', now)
    await assert.rejects(engine.sync({ downloadBooks: false }), e => e.kind === 'protocol' && /incomplete/.test(e.message))
    now += 2 * 60 * 60_000
    const result = await engine.sync({ downloadBooks: false })
    assert.equal(result.records, 1)
})

test('verified segments are cached and not downloaded again', async t => {
    const { server, engine } = await setup(t)
    appCloud(server)
    await engine.sync({ downloadBooks: false })
    const gets = () => server.requests.filter(r => r.startsWith('GET ZenRead/v1/log/')).length
    const first = gets()
    await engine.sync({ downloadBooks: false })
    assert.equal(gets(), first)
})

test('an unchanged cloud log is not read again; a new segment is', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    const first = await engine.sync({ downloadBooks: false })
    const state = await library.loadState()
    let reading = 0
    await engine.sync({ downloadBooks: false, onProgress: (phase, done) => { if (phase === 'reading' && done !== undefined) reading++ } })
    assert.equal(reading, 0, 'segments not parsed again')
    assert.deepEqual([...(await library.loadState()).records], [...state.records])

    putSegment(server, [progress(ids.epub, 'epubcfi(/6/4!/4/2/1:9)', 0.5, 400)])
    const third = await engine.sync({ downloadBooks: false })
    assert.equal(third.records, first.records)
    assert.equal((await library.loadState()).records.get(`progress/${ids.epub}`).data.progress, 0.5)

    // After publishing, the next sync reads the log again (state is not exactly the listed segments).
    await library.setProgress(ids.epub, { location: 'epubcfi(/6/4!/4/2/1:12)', progress: 0.6 }, { device: 'cli-device', now: 500 })
    await engine.sync({ downloadBooks: false })
    reading = 0
    await engine.sync({ downloadBooks: false, onProgress: (phase, done) => { if (phase === 'reading' && done !== undefined) reading++ } })
    assert.equal(reading, server.list('ZenRead/v1/log/').length)
    assert.equal((await library.loadState()).records.get(`progress/${ids.epub}`).data.progress, 0.6)
})

test('a rate limit during parallel downloads stops further requests', async t => {
    const { server, engine } = await setup(t)
    putManifest(server)
    const books = Array.from({ length: 10 }, (_, i) => putBook(server, `book ${i}`))
    putSegment(server, books.map((id, i) => bookRecord(id, `Book ${i}`, { updatedAt: 100 + i })))
    let gets = 0
    server.intercept = (req, rel) => {
        if (req.method === 'GET' && rel?.startsWith('ZenRead/v1/books/') && ++gets === 2) return { status: 429, headers: { 'Retry-After': '60' } }
    }
    await assert.rejects(engine.sync(), e => e.kind === 'rateLimited')
    const sent = server.requests.filter(r => r.startsWith('GET ZenRead/v1/books/')).length
    assert.ok(sent <= 4, `${sent} book requests`)
    const before = server.requests.length
    await assert.rejects(engine.sync(), e => e.kind === 'rateLimited')
    assert.equal(server.requests.length, before, 'cooldown: nothing sent')
})

test('two syncs at once: the second is refused', async t => {
    const { server, engine } = await setup(t)
    appCloud(server)
    const [a, b] = await Promise.allSettled([engine.sync({ downloadBooks: false }), engine.sync({ downloadBooks: false })])
    assert.deepEqual([a.status, b.status].sort(), ['fulfilled', 'rejected'])
    assert.equal((a.status === 'rejected' ? a : b).reason.code, 'LOCKED')
})

test('a slow local clock cannot put a new position behind the known one', async t => {
    const { server, library, engine } = await setup(t)
    const ids = appCloud(server)
    await engine.sync({ downloadBooks: false })
    const record = await library.setProgress(ids.epub, { location: 'epubcfi(/6/6!/4/2/1:0)', progress: 0.5 }, { device: 'cli-device', now: 50 })
    assert.equal(record.updatedAt, 201)
})
