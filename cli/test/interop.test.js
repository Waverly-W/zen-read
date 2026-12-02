// Contract with the app's sync engine (data/sync).
//
// test/fixtures/interop/ holds the files the app's real SyncEngine wrote for one book with
// a reading position and a highlight (`APP_SEGMENT`), plus the segment this CLI publishes
// on top of it. The app's `CliInteropTest` syncs a fresh device from the same files, so a
// format change on either side breaks one of the two tests.
//
// After an intended change to what the CLI writes, regenerate the CLI segment with
//   ZENREAD_UPDATE_FIXTURES=1 npm test
// and run the app's test: ./gradlew :data:sync:testDebugUnitTest --tests '*CliInteropTest'
import assert from 'node:assert/strict'
import { readFile, readdir, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { Library } from '../src/library.js'
import { SyncEngine } from '../src/sync/engine.js'
import { WebDavTransport } from '../src/transport/webdav.js'
import { startFakeWebDav } from './fake-webdav.js'
import { tempDir } from './helpers.js'

const FIXTURE = fileURLToPath(new URL('./fixtures/interop/', import.meta.url))
const LOG = 'ZenRead/v1/log'
const APP_SEGMENT = '9c150c7a0bd24691066ea0fa559091f64a241d8a33faeb985efb2e6be719bdc5.json'
const BOOK = 'c6142cdbbd05b7f761a73a0e6e74bcf2fa20e936985f036e0279faf6016f0104'

// What the CLI writes; CliInteropTest.kt expects the same values.
const CLI = { device: 'cli-0001', now: 1_764_200_100_000, location: 'epubcfi(/6/4!/4/2/1:7)', progress: 0.6 }

async function files(dir, prefix = '') {
    const out = []
    for (const entry of await readdir(path.join(dir, prefix), { withFileTypes: true })) {
        const rel = prefix ? `${prefix}/${entry.name}` : entry.name
        if (entry.isDirectory()) out.push(...await files(dir, rel))
        else out.push(rel)
    }
    return out
}

test('the CLI reads what the app wrote, and publishes the segment the app test expects', async t => {
    const server = await startFakeWebDav()
    t.after(() => server.close())
    const cliSegments = []
    for (const rel of await files(FIXTURE)) {
        if (rel.startsWith(`${LOG}/`) && rel !== `${LOG}/${APP_SEGMENT}`) cliSegments.push(rel)
        else server.put(rel, await readFile(path.join(FIXTURE, rel)))
    }

    const transport = new WebDavTransport({ url: server.url, username: server.user, password: server.pass })
    const library = new Library({ dataDir: await tempDir(t), identity: transport.identity })
    const engine = new SyncEngine({ transport, library, device: CLI.device, clock: () => CLI.now })

    const first = await engine.sync()
    assert.deepEqual(first.downloaded.map(b => b.id), [BOOK])
    const [book] = (await library.books()).books
    assert.equal(book.title, '白鲸记')
    assert.equal(book.author, 'Herman Melville')
    assert.equal(book.location, 'epubcfi(/6/4!/4/2/1:0)')
    assert.equal(book.progress, 0.42)
    assert.equal(await readFile(book.file, 'utf8'), 'moby')
    assert.ok((await library.loadState()).records.has('annotation/92a570bd-d404-4131-9096-2a3a54caab58'))

    await library.setProgress(BOOK, { location: CLI.location, progress: CLI.progress }, { device: CLI.device, now: CLI.now })
    const second = await engine.sync()
    assert.equal(second.pushed, 1)
    const published = server.list(`${LOG}/`).filter(rel => rel !== `${LOG}/${APP_SEGMENT}`)
    assert.equal(published.length, 1)
    const bytes = server.get(published[0])

    if (process.env.ZENREAD_UPDATE_FIXTURES) {
        for (const old of cliSegments) await rm(path.join(FIXTURE, old))
        await writeFile(path.join(FIXTURE, published[0]), bytes)
        return
    }
    assert.deepEqual(cliSegments, published, 'the CLI segment fixture is current (see the header to regenerate)')
    assert.ok(bytes.equals(await readFile(path.join(FIXTURE, published[0]))))
})
