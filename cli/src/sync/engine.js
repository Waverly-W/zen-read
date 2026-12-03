// One synchronization between the CLI and the cloud. A reduced form of data/sync
// `SyncEngine.kt`:
//
// 1. Check `manifest.json`; refuse formats from newer app versions.
// 2. Read and merge every log segment (verified ones come from the local cache).
// 3. Publish the CLI's own pending records (reading progress) that beat the cloud, as one
//    new immutable segment.
// 4. Save the merged cloud state locally; drop pending records the cloud now has.
// 5. Download book files (EPUB / MOBI / FB2) that are not here yet, verifying SHA-256.
//
// What the app does and the CLI deliberately does not: apply records to a database, upload
// books or covers, compact the log, delete anything remote.
import { randomUUID } from 'node:crypto'
import { mkdir, rename, rm } from 'node:fs/promises'
import path from 'node:path'
import { forEachConcurrent } from './concurrency.js'
import { SyncError, incompatibleError, protocolError } from './errors.js'
import { FORMAT, LOG, MANIFEST, ROOT, VERSION, bookPath } from './layout.js'
import { compare, merge } from './merge.js'
import { recordKey } from './record.js'
import { SegmentLog } from './segment-log.js'

const DOWNLOAD_CONCURRENCY = 3

export class SyncEngine {
    constructor({ transport, library, device, clock = Date.now }) {
        this.transport = transport
        this.library = library
        this.device = device
        this.clock = clock
        this.log = new SegmentLog({ transport, cacheDir: library.segmentsDir, clock })
    }

    /**
     * @param {{downloadBooks?: boolean, includeHidden?: boolean,
     *          onProgress?: (phase: string, done?: number, total?: number) => void}} [options]
     */
    async sync({ downloadBooks = true, includeHidden = false, onProgress = () => {} } = {}) {
        return this.library.withLock(async () => {
            onProgress('connecting')
            const pending = await this.library.loadPending()
            const hasCloudData = await this.#checkManifest({ createIfMissing: pending.size > 0 })
            if (!hasCloudData) {
                return { cloudEmpty: true, records: 0, pushed: 0, downloaded: [], missing: [], failed: [] }
            }

            onProgress('reading')
            // With nothing to publish, the last sync's state is the merge of the segments it
            // read; if the cloud still lists exactly those, it is reused as is.
            const state = pending.size ? null : await this.library.loadState()
            const known = state?.segments ? { segments: state.segments, records: state.records } : null
            const remote = await this.log.read((done, total) => onProgress('reading', done, total), known)

            const toPublish = [...pending.values()].filter(record => {
                const current = remote.records.get(recordKey(record))
                return !current || compare(record, current) > 0
            })
            if (toPublish.length) {
                onProgress('publishing')
                await this.log.publish(toPublish, this.device)
                merge(toPublish, remote.records)
            }
            // After a publish the records are no longer exactly those of the listed segments.
            await this.library.saveState(remote.records, this.clock(), toPublish.length ? null : remote.segments)
            await this.library.prunePending(remote.records)

            const result = { cloudEmpty: false, records: remote.records.size, pushed: toPublish.length, downloaded: [], missing: [], failed: [] }
            if (downloadBooks) await this.#downloadBooks(result, includeHidden, onProgress)
            return result
        })
    }

    /**
     * Checks that the server can hold the sync folder (create, write, read back, list and
     * delete a probe file) and that any cloud data is in a format we understand. Returns
     * whether the cloud already has Zen Read data.
     */
    async testConnection() {
        await this.transport.ensureDirectory(ROOT)
        const name = `.probe-${randomUUID()}`
        const probe = `${ROOT}/${name}`
        const content = Buffer.from(`Zen Read connection test ${this.clock()}`)
        await this.transport.write(probe, content, 'text/plain')
        try {
            const back = await this.transport.read(probe)
            if (!back) throw protocolError('The test file vanished after upload')
            if (!back.equals(content)) throw protocolError('The test file came back different')
            const listing = (await this.transport.list(ROOT)) ?? []
            if (!listing.some(e => e.name === name)) throw protocolError('The server does not list uploaded files')
        } finally {
            await this.transport.delete(probe).catch(() => {})
        }
        return this.#checkManifest({ createIfMissing: false })
    }

    /** Downloads one book's file now; returns false when the cloud does not have it. */
    async downloadBook(book) {
        await mkdir(path.dirname(book.file), { recursive: true })
        const temp = path.join(path.dirname(book.file), `.${path.basename(book.file)}.${process.pid}.download`)
        try {
            const got = await this.transport.download(bookPath(book.id, book.extension), temp)
            if (!got) return false
            if (got.sha256 !== book.id) throw protocolError('Downloaded book does not match its checksum')
            await rename(temp, book.file)
            return true
        } finally {
            await rm(temp, { force: true })
        }
    }

    async #downloadBooks(result, includeHidden, onProgress) {
        const { books } = await this.library.books()
        const wanted = books.filter(b => b.supported && !b.downloaded && (includeHidden || !b.hidden))
        // A few at a time; results are reported in shelf order.
        await forEachConcurrent(wanted, DOWNLOAD_CONCURRENCY, async (book, index) => {
            onProgress('books', index, wanted.length)
            try {
                return { book, found: await this.downloadBook(book) }
            } catch (e) {
                // Rate limits and auth failures stop the run; a bad file only skips that book.
                if (e instanceof SyncError && e.kind === 'protocol') return { book, error: e }
                throw e
            }
        }, ({ book, found, error }) => {
            if (error) result.failed.push({ book, error })
            else if (found) result.downloaded.push(book)
            else result.missing.push(book)
        })
    }

    /** True when the cloud has Zen Read data (after creating the manifest if asked to). */
    async #checkManifest({ createIfMissing }) {
        const bytes = await this.transport.read(MANIFEST, 64 * 1024)
        if (bytes === null) {
            if (!createIfMissing) return false
            await this.transport.ensureDirectory(LOG)
            await this.transport.write(MANIFEST, Buffer.from(JSON.stringify({ format: FORMAT, version: VERSION, createdAt: this.clock() })))
            return true
        }
        let manifest
        try {
            manifest = JSON.parse(bytes.toString('utf8'))
        } catch {
            throw protocolError('The cloud folder has an unreadable manifest.json')
        }
        if (manifest?.format !== FORMAT) throw protocolError('The cloud folder is not a Zen Read sync folder')
        if ((manifest.version ?? 0) > VERSION) throw incompatibleError('Cloud data was written by a newer version of Zen Read')
        return true
    }
}
