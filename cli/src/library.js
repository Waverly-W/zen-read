// The CLI's local copy of one cloud account.
//
//   <data>/accounts/<id>/state.json   every record of the last sync, merged (read-only mirror)
//   <data>/accounts/<id>/pending.json records written here and not yet seen in the cloud
//   <data>/accounts/<id>/segments/    verified cloud segments (immutable cache)
//   <data>/accounts/<id>/policy.json  rate-limit cooldown
//   <data>/books/<sha256>.<ext>       downloaded book files, shared by all accounts
//
// The CLI only ever publishes what it wrote itself (pending.json). Everything else (books,
// annotations, groups, kinds from newer app versions) is mirrored, never re-published.
import { createHash } from 'node:crypto'
import { existsSync, readFileSync, writeFileSync, mkdirSync, renameSync } from 'node:fs'
import { mkdir, open, readFile, rename, rm, stat, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { FORMATS } from './sync/layout.js'
import { compare, merge } from './sync/merge.js'
import { RecordKind, progressRecord, recordKey } from './sync/record.js'

const LOCK_STALE_MS = 10 * 60_000
const CLI_VERSION = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version

export class Library {
    constructor({ dataDir, identity }) {
        this.dataDir = dataDir
        this.accountDir = path.join(dataDir, 'accounts', createHash('sha256').update(identity).digest('hex').slice(0, 24))
        this.booksDir = path.join(dataDir, 'books')
        this.segmentsDir = path.join(this.accountDir, 'segments')
    }

    // --- State -----------------------------------------------------------------------------

    /**
     * {syncedAt: number|null, records: Map<key, record>, segments: Set<name>|null} from the
     * last sync. `segments` names the cloud segments `records` is exactly the merge of; null
     * when unknown or written by another version of the CLI (which may read records differently).
     */
    async loadState() {
        const json = await readJson(path.join(this.accountDir, 'state.json'))
        const segments = json?.cli === CLI_VERSION && Array.isArray(json.segments) ? new Set(json.segments) : null
        return { syncedAt: json?.syncedAt ?? null, records: toMap(json?.records), segments }
    }

    async saveState(records, syncedAt, segments = null) {
        const json = { syncedAt, records: [...records.values()] }
        if (segments) Object.assign(json, { cli: CLI_VERSION, segments: [...segments] })
        await writeJson(path.join(this.accountDir, 'state.json'), json)
    }

    async loadPending() {
        return toMap((await readJson(path.join(this.accountDir, 'pending.json')))?.records)
    }

    async savePending(records) {
        await writeJson(path.join(this.accountDir, 'pending.json'), { records: [...records.values()] })
    }

    /** Drops pending records the cloud already has (or has something newer than). */
    async prunePending(cloud) {
        const pending = await this.loadPending()
        let changed = false
        for (const [key, record] of pending) {
            const remote = cloud.get(key)
            if (remote && compare(record, remote) <= 0) {
                pending.delete(key)
                changed = true
            }
        }
        if (changed) await this.savePending(pending)
        return pending
    }

    /**
     * Records a reading position to publish on the next sync. The clock never goes behind
     * the version we already know, so a slightly slow clock cannot lose the position.
     */
    async setProgress(book, { location, progress }, { device, now = Date.now() }) {
        const key = `${RecordKind.PROGRESS}/${book}`
        const [state, pending] = await Promise.all([this.loadState(), this.loadPending()])
        // The version view() would show: the cloud mirror's, unless the pending one wins.
        const mirrored = state.records.get(key)
        const queued = pending.get(key)
        const known = queued && (!mirrored || compare(queued, mirrored) > 0) ? queued : mirrored
        const updatedAt = Math.max(now, (known?.updatedAt ?? 0) + 1)
        const record = progressRecord({ book, location, progress, updatedAt, device })
        pending.set(recordKey(record), record)
        await this.savePending(pending)
        return record
    }

    /** The cloud mirror with pending local changes merged on top. */
    async view() {
        const state = await this.loadState()
        const records = new Map(state.records)
        merge((await this.loadPending()).values(), records)
        return { syncedAt: state.syncedAt, records }
    }

    // --- Books -----------------------------------------------------------------------------

    /**
     * Live books, most recently read first:
     * {id, title, author, format, extension, supported, hidden, group, createdAt,
     *  location, progress, readAt, file, downloaded}.
     */
    async books() {
        const { syncedAt, records } = await this.view()
        const get = (kind, id) => {
            const r = records.get(`${kind}/${id}`)
            return r && !r.deleted ? r.data : null
        }
        const books = []
        for (const record of records.values()) {
            if (record.kind !== RecordKind.BOOK || record.deleted || !record.data) continue
            const { title, author, format, createdAt } = record.data
            const known = FORMATS[format]
            const progress = records.get(`${RecordKind.PROGRESS}/${record.id}`)
            const groupId = get(RecordKind.BOOK_GROUP, record.id)?.group
            const file = known ? this.bookFile(record.id, known.extension) : null
            books.push({
                id: record.id,
                title,
                author,
                format,
                extension: known?.extension ?? null,
                supported: !!known?.supported,
                hidden: get(RecordKind.BOOK_HIDDEN, record.id)?.hidden === true,
                group: groupId ? folderPath(get, groupId) : null,
                createdAt,
                location: progress?.data?.location ?? null,
                progress: progress?.data?.progress ?? 0,
                readAt: progress?.data ? progress.updatedAt : null,
                file,
                downloaded: file !== null && existsSync(file),
            })
        }
        books.sort((a, b) => (b.readAt ?? 0) - (a.readAt ?? 0) || b.createdAt - a.createdAt || (a.id < b.id ? -1 : 1))
        return { syncedAt, books }
    }

    bookFile(hash, extension) {
        return path.join(this.booksDir, `${hash}.${extension}`)
    }

    // --- Lock ------------------------------------------------------------------------------

    /** Runs `fn` while holding this account's sync lock; throws `{code: 'LOCKED'}` when busy. */
    async withLock(fn) {
        await mkdir(this.accountDir, { recursive: true })
        const lock = path.join(this.accountDir, 'sync.lock')
        let handle
        for (let attempt = 0; attempt < 2 && !handle; attempt++) {
            try {
                handle = await open(lock, 'wx')
            } catch (e) {
                if (e.code !== 'EEXIST') throw e
                const age = Date.now() - ((await stat(lock).catch(() => null))?.mtimeMs ?? 0)
                if (age < LOCK_STALE_MS) throw Object.assign(new Error('Another sync is running'), { code: 'LOCKED' })
                await rm(lock, { force: true })
            }
        }
        if (!handle) throw Object.assign(new Error('Another sync is running'), { code: 'LOCKED' })
        try {
            await handle.writeFile(String(process.pid))
            await handle.close()
            return await fn()
        } finally {
            await rm(lock, { force: true })
        }
    }

    /** Synchronous JSON storage for the request policy's cooldown. */
    policyState() {
        const file = path.join(this.accountDir, 'policy.json')
        return {
            load: () => {
                try { return JSON.parse(readFileSync(file, 'utf8')) } catch { return {} }
            },
            save: value => {
                try {
                    mkdirSync(this.accountDir, { recursive: true })
                    writeFileSync(`${file}.tmp`, JSON.stringify(value))
                    renameSync(`${file}.tmp`, file)
                } catch { /* best effort */ }
            },
        }
    }
}

/** The books `ls` lists and `read` opens, in the same order: readable here, private ones on request. */
export const shelf = (books, includePrivate = false) => books.filter(b => b.supported && (includePrivate || !b.hidden))

const toMap = records => new Map((Array.isArray(records) ? records : []).map(r => [recordKey(r), r]))

async function readJson(file) {
    try {
        return JSON.parse(await readFile(file, 'utf8'))
    } catch (e) {
        if (e.code === 'ENOENT') return null
        if (e instanceof SyntaxError) return null
        throw e
    }
}

async function writeJson(file, value) {
    await mkdir(path.dirname(file), { recursive: true })
    const temp = `${file}.${process.pid}.tmp`
    await writeFile(temp, JSON.stringify(value))
    await rename(temp, file)
}

/**
 * "Fiction / Sci-fi" for a book in folder [id]; null when the folder is gone. Parents that are
 * missing or loop (concurrent moves on two devices) end the path, as in the app.
 */
function folderPath(get, id) {
    const names = []
    const seen = new Set()
    let cursor = id
    while (cursor && !seen.has(cursor)) {
        seen.add(cursor)
        const group = get(RecordKind.GROUP, cursor)
        if (!group) break
        names.unshift(group.name)
        cursor = get(RecordKind.GROUP_PARENT, cursor)?.parent ?? null
    }
    return names.length ? names.join(' / ') : null
}
