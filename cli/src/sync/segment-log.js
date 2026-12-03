// The record log in `ZenRead/v1/log/`, after data/sync `SegmentLog.kt`.
//
// Every publish writes a new file named by the SHA-256 of its bytes and never changes it, so
// devices publish concurrently without locks. Readers verify the digest. Verified segments
// are cached locally (they are immutable, so never downloaded twice).
//
// The CLI never compacts and never deletes anything in the cloud: compaction stays with the
// app, which understands every record kind it rewrites.
import { createHash } from 'node:crypto'
import { mkdir, readFile, readdir, rename, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { forEachConcurrent } from './concurrency.js'
import { incompatibleError, protocolError } from './errors.js'
import { LOG, SEGMENT_FORMAT, VERSION, segmentDigest, segmentPath } from './layout.js'
import { merge } from './merge.js'
import { encodable, validated } from './record.js'

export const MAX_SEGMENT_BYTES = 64 * 1024 * 1024
const READ_ATTEMPTS = 3
/** Segments downloaded at once. */
export const CONCURRENCY = 4
const CORRUPT_GRACE_MS = 60 * 60_000

const sha256Hex = bytes => createHash('sha256').update(bytes).digest('hex')

class Vanished extends Error {}

export class SegmentLog {
    constructor({ transport, cacheDir, clock = Date.now }) {
        this.transport = transport
        this.cacheDir = cacheDir
        this.clock = clock
    }

    /**
     * Every record in the cloud, merged: {records: Map<key, record>, segments: Set<name>}.
     * `known` ({segments: Set<name>, records}) is the result of an earlier read: when the
     * cloud lists exactly those segments (immutable, named by digest), its records are reused
     * instead of parsing every segment again.
     */
    async read(onSegment = () => {}, known = null) {
        for (let attempt = 0; attempt < READ_ATTEMPTS; attempt++) {
            const listing = (await this.transport.list(LOG)) ?? []
            const segments = listing.filter(e => !e.isDirectory && segmentDigest(e.name) !== null)
            const names = new Set(segments.map(s => s.name))
            if (known && names.size === known.segments.size && [...names].every(n => known.segments.has(n))) {
                return { records: new Map(known.records), segments: names }
            }
            try {
                const records = new Map()
                // Downloaded a few at a time, merged in listing order as before.
                await forEachConcurrent(segments, CONCURRENCY, (entry, index) => {
                    onSegment(index, segments.length)
                    return this.#load(entry)
                }, segment => {
                    if (segment) merge(segment.records.map(validated).filter(Boolean), records)
                })
                await this.#pruneCache(names)
                return { records, segments: names }
            } catch (e) {
                // Removed by a concurrent compaction; its successor is in the next listing.
                if (!(e instanceof Vanished)) throw e
            }
        }
        throw protocolError('Cloud records keep changing; try again later')
    }

    /** Publishes `records` as a new segment and returns its file name. */
    async publish(records, device) {
        const segment = {
            format: SEGMENT_FORMAT,
            version: VERSION,
            device,
            createdAt: this.clock(),
            records: [...records].map(encodable).sort((a, b) =>
                a.kind < b.kind ? -1 : a.kind > b.kind ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0),
        }
        const bytes = Buffer.from(JSON.stringify(segment), 'utf8')
        if (bytes.length > MAX_SEGMENT_BYTES) throw protocolError('Too many changes for one upload')
        const digest = sha256Hex(bytes)
        const remote = segmentPath(digest)
        await this.transport.write(remote, bytes)
        const stored = await this.transport.stat(remote)
        if (!stored || (stored.size !== null && stored.size !== undefined && stored.size !== bytes.length)) {
            throw protocolError(`Upload of ${remote} was not confirmed`)
        }
        await this.#cache(`${digest}.json`, bytes)
        return `${digest}.json`
    }

    async #load(entry) {
        const name = entry.name
        const digest = segmentDigest(name)
        const cached = path.join(this.cacheDir, name)
        try {
            return parse(await readFile(cached))
        } catch (e) {
            if (e.code !== 'ENOENT') await rm(cached, { force: true })
        }
        const bytes = await this.transport.read(segmentPath(digest), MAX_SEGMENT_BYTES)
        if (bytes === null) throw new Vanished()
        if (sha256Hex(bytes) !== digest) {
            // An interrupted upload on a server without atomic MOVE. Wait for it to finish
            // (or be retried) for a while, then stop letting it block every sync.
            const age = entry.modifiedAt !== null && entry.modifiedAt !== undefined ? this.clock() - entry.modifiedAt : null
            if (age !== null && age > CORRUPT_GRACE_MS) return null
            throw protocolError(`Cloud segment ${name} is incomplete; try again later`)
        }
        const segment = parse(bytes)
        await this.#cache(name, bytes)
        return segment
    }

    async #cache(name, bytes) {
        try {
            await mkdir(this.cacheDir, { recursive: true })
            const temp = path.join(this.cacheDir, `.${name}.tmp`)
            await writeFile(temp, bytes)
            await rename(temp, path.join(this.cacheDir, name))
        } catch { /* the cache is an optimization */ }
    }

    async #pruneCache(keep) {
        let names
        try { names = await readdir(this.cacheDir) } catch { return }
        await Promise.all(names.filter(n => !keep.has(n)).map(n => rm(path.join(this.cacheDir, n), { force: true })))
    }
}

function parse(bytes) {
    let segment
    try {
        segment = JSON.parse(bytes.toString('utf8'))
    } catch {
        throw protocolError('Unreadable cloud segment')
    }
    if (segment?.format !== SEGMENT_FORMAT) throw protocolError('Unknown cloud segment format')
    const version = segment.version ?? VERSION
    if (!Number.isInteger(version)) throw protocolError('Unreadable cloud segment')
    if (version > VERSION) throw incompatibleError('Cloud data was written by a newer version of Zen Read')
    if (!Array.isArray(segment.records)) throw protocolError('Unreadable cloud segment')
    return segment
}
