// WebDAV over fetch, after data/sync `WebDavTransport.kt`.
//
// Paths are relative to the configured URL, use `/` and never start with `/`.
// Server quirks handled the same way as the app:
// - Credentials are sent preemptively as Basic; a Digest challenge switches to Digest.
// - Redirects are never followed automatically, so credentials cannot leak to another
//   origin. PROPFIND follows only same-origin redirects that add or remove a trailing slash.
// - Listings follow `Link: <…>; rel="next"` pages (Jianguoyun pages at 750 entries).
// - Parent collections are created before PUT; 405 on MKCOL means it already exists.
// - Writes go to a hidden `.zenread-<uuid>.part` and are MOVEd into place; servers
//   without MOVE fall back to a direct PUT.
// - HTTP 429/503 trip a cooldown (RequestPolicy).
import { createHash, randomUUID } from 'node:crypto'
import { createWriteStream } from 'node:fs'
import { Readable, Transform } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { SyncError, configError, httpError, protocolError, rateLimited } from '../sync/errors.js'
import { DigestAuth, parseDigestChallenge } from './digest.js'
import { PROPFIND_BODY, nextLink, parseMultistatus } from './xml.js'
import { RequestPolicy, isJianguoyun } from './policy.js'

const MAX_LISTING_BYTES = 16 * 1024 * 1024
const MAX_ENTRIES = 50_000
const MAX_PAGES = 1000
export const MAX_READ_BYTES = 64 * 1024 * 1024
const REQUEST_TIMEOUT_MS = 60_000
const DOWNLOAD_TIMEOUT_MS = 30 * 60_000

/** The base URL with a trailing slash; throws a config error when unusable. */
export function baseUrl(url) {
    let parsed
    try {
        parsed = new URL(String(url).trim())
    } catch {
        throw configError('Enter an http:// or https:// WebDAV URL')
    }
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') throw configError('Enter an http:// or https:// WebDAV URL')
    if (parsed.username || parsed.password) throw configError('Put the user name and password in their own fields, not in the URL')
    if (parsed.search || parsed.hash || String(url).includes('?') || String(url).includes('#')) {
        throw configError('The WebDAV URL must not contain ? or #')
    }
    if (!parsed.pathname.endsWith('/')) parsed.pathname += '/'
    return parsed
}

/** Validates a relative path built from untrusted input. */
export function checkRelativePath(path) {
    const segments = path.split('/')
    if (!path || path.includes('\\') || segments.some(s => !s || s === '.' || s === '..') ||
        [...path].some(c => c.charCodeAt(0) < 0x20 || c.charCodeAt(0) === 0x7f)) {
        throw protocolError('Unsafe remote path')
    }
}

const effectivePort = url => url.port || (url.protocol === 'https:' ? '443' : '80')

/** Stable, secret-free id of a WebDAV account (same shape as the app's); keys local caches. */
export const webdavIdentity = (url, username) =>
    `webdav|${url.protocol.slice(0, -1)}://${url.hostname}:${effectivePort(url)}${url.pathname}|${username}`
const decodeSegments = pathname => pathname.split('/').filter(Boolean).map(s => {
    try { return decodeURIComponent(s) } catch { return s }
})
const sameOrigin = (a, b) => a.protocol === b.protocol && a.hostname === b.hostname && effectivePort(a) === effectivePort(b)
const trimSlash = s => s.replace(/\/+$/, '')

export class WebDavTransport {
    #digest = null
    #moveSupported = null
    #knownDirectories = new Set()

    /**
     * @param {{url: string, username?: string, password?: string, policy?: RequestPolicy,
     *          fetch?: typeof fetch}} options
     */
    constructor({ url, username = '', password = '', policy, fetch = globalThis.fetch }) {
        this.root = baseUrl(url)
        this.username = username
        this.password = password
        this.fetch = fetch
        this.jianguoyun = isJianguoyun(this.root)
        this.policy = policy ?? new RequestPolicy({ jianguoyun: this.jianguoyun })
        this.label = `WebDAV · ${this.root.hostname}`
        this.identity = webdavIdentity(this.root, username)
    }

    /** Children of a directory as [{name, isDirectory, size, etag, modifiedAt}]; null when missing. */
    async list(path) {
        const base = this.#url(path, true)
        let target = base
        const entries = new Map()
        let redirects = 0
        let pages = 0
        for (;;) {
            const response = await this.#propfind(target, 1)
            if (response.status === 404) {
                await discard(response)
                if (pages === 0 && redirects === 0) return null
                throw httpError(404, `Directory vanished: ${path}`)
            }
            if ([301, 302, 307, 308].includes(response.status)) {
                await discard(response)
                if (++redirects > 3) throw protocolError('Too many redirects')
                target = this.#directoryRedirect(response, target)
                continue
            }
            if (response.status !== 207) throw await failure(response, `list ${path}`)
            const resources = parseMultistatus(await readText(response, MAX_LISTING_BYTES))
            if (!resources.length) throw protocolError('Empty WebDAV listing')
            for (const resource of resources) {
                const name = this.#childName(target, base, resource)
                if (name === null) continue
                if (resource.status !== null && resource.status !== 200) continue
                entries.set(name, {
                    name,
                    isDirectory: resource.isCollection,
                    size: resource.contentLength,
                    etag: resource.etag,
                    modifiedAt: resource.lastModified,
                })
                if (entries.size > MAX_ENTRIES) throw protocolError('Directory too large')
            }
            const link = nextLink(response.headers.get('link'))
            if (!link) break
            let resolved
            try { resolved = new URL(link, target) } catch { resolved = null }
            if (!resolved || !sameOrigin(resolved, base) || trimSlash(resolved.pathname) !== trimSlash(base.pathname)) {
                throw protocolError('Invalid listing page link')
            }
            if (++pages > MAX_PAGES) throw protocolError('Too many listing pages')
            target = resolved
        }
        return [...entries.values()]
    }

    /** Metadata of a file; null when it does not exist. */
    async stat(path) {
        checkRelativePath(path)
        const response = await this.#propfind(this.#url(path), 0)
        if (response.status === 404) return discard(response).then(() => null)
        if (response.status !== 207) throw await failure(response, `stat ${path}`)
        const [resource] = parseMultistatus(await readText(response, MAX_LISTING_BYTES))
        if (!resource) throw protocolError('Empty WebDAV response')
        if (resource.status === 404) return null
        if (!resource.hasProperties) throw protocolError('WebDAV properties unreadable')
        return {
            name: path.slice(path.lastIndexOf('/') + 1),
            isDirectory: resource.isCollection,
            size: resource.contentLength,
            etag: resource.etag,
            modifiedAt: resource.lastModified,
        }
    }

    /** Whole content of a small file as a Buffer; null when it does not exist. */
    async read(path, maxBytes = MAX_READ_BYTES) {
        checkRelativePath(path)
        const response = await this.#send('GET', this.#url(path))
        if (response.status === 404) return discard(response).then(() => null)
        if (response.status !== 200) throw await failure(response, `read ${path}`)
        return readBytes(response, maxBytes)
    }

    /**
     * Streams a file to `target` (a local path, overwritten). Returns {size, sha256} of what
     * was written, or null when the remote file does not exist.
     */
    async download(path, target) {
        checkRelativePath(path)
        const response = await this.#send('GET', this.#url(path), { timeout: DOWNLOAD_TIMEOUT_MS })
        if (response.status === 404) return discard(response).then(() => null)
        if (response.status !== 200) throw await failure(response, `download ${path}`)
        const hash = createHash('sha256')
        let size = 0
        const meter = new Transform({
            transform(chunk, _encoding, callback) {
                hash.update(chunk)
                size += chunk.length
                callback(null, chunk)
            },
        })
        try {
            await pipeline(Readable.fromWeb(response.body), meter, createWriteStream(target))
        } catch (e) {
            throw networkError(e)
        }
        return { size, sha256: hash.digest('hex') }
    }

    async write(path, bytes, contentType = 'application/json') {
        await this.#putAtomically(path, Buffer.from(bytes), contentType)
    }

    /** Deletes a file; succeeds when it is already gone. */
    async delete(path) {
        checkRelativePath(path)
        const response = await this.#send('DELETE', this.#url(path))
        await discard(response)
        if (![200, 202, 204, 404].includes(response.status)) throw httpError(response.status, `delete ${path}: HTTP ${response.status}`)
    }

    /** Creates a directory and its parents. */
    async ensureDirectory(path) {
        await this.#mkcol(path.replace(/^\/+|\/+$/g, ''))
    }

    // --- Internals ----------------------------------------------------------------------

    async #mkcol(path) {
        if (!path || this.#knownDirectories.has(path)) return
        checkRelativePath(path)
        const attempt = async () => {
            const response = await this.#send('MKCOL', this.#url(path, true))
            await discard(response)
            return response.status
        }
        let status = await attempt()
        if (status === 409) {
            // Parent missing: create the chain top-down, then retry.
            await this.#mkcol(parentOf(path))
            status = await attempt()
        }
        if (![200, 201, 204, 405].includes(status)) {
            if (status === 401) throw httpError(401)
            // Some servers answer MKCOL on an existing collection with 403/409/301.
            if ((await this.stat(path))?.isDirectory !== true) {
                throw httpError(status, `MKCOL ${path}: HTTP ${status}`)
            }
        }
        for (let current = path; current; current = parentOf(current)) this.#knownDirectories.add(current)
    }

    async #putAtomically(path, body, contentType) {
        checkRelativePath(path)
        const parent = parentOf(path)
        await this.#mkcol(parent)
        if (this.#moveSupported !== false) {
            const temp = (parent ? `${parent}/` : '') + `.zenread-${randomUUID()}.part`
            await this.#put(temp, body, contentType)
            let moved
            try {
                moved = await this.#move(temp, path)
            } catch (e) {
                await this.delete(temp).catch(() => {})
                throw e
            }
            if (moved) {
                this.#moveSupported = true
                return
            }
            this.#moveSupported = false
            await this.delete(temp).catch(() => {})
        }
        await this.#put(path, body, contentType)
    }

    async #put(path, body, contentType) {
        const attempt = async () => {
            const response = await this.#send('PUT', this.#url(path), { body, headers: { 'Content-Type': contentType } })
            await discard(response)
            return response.status
        }
        let status = await attempt()
        if (status === 409) {
            this.#knownDirectories.delete(parentOf(path))
            await this.#mkcol(parentOf(path))
            status = await attempt()
        }
        if (![200, 201, 204].includes(status)) throw this.#statusFailure(status, `upload ${path}`)
    }

    /** True when moved; false when the server does not support MOVE. */
    async #move(from, to) {
        const response = await this.#send('MOVE', this.#url(from), {
            headers: { Destination: this.#url(to).href, Overwrite: 'T' },
        })
        await discard(response)
        if ([200, 201, 204].includes(response.status)) return true
        if ([400, 405, 501, 502].includes(response.status)) return false
        throw this.#statusFailure(response.status, `move to ${to}`)
    }

    #propfind(url, depth) {
        return this.#send('PROPFIND', url, {
            body: PROPFIND_BODY,
            headers: { Depth: String(depth), Accept: 'application/xml, text/xml', 'Content-Type': 'application/xml; charset=utf-8' },
        })
    }

    /** Sends with credentials and the request policy; retries once on a Digest challenge. */
    async #send(method, url, { body, headers = {}, timeout = REQUEST_TIMEOUT_MS } = {}) {
        const usedDigest = this.#digest
        let response = await this.#fetchOnce(method, url, body, headers, timeout)
        if (response.status === 401) {
            const challenge = parseDigestChallenge(response.headers.get('www-authenticate'))
            const auth = challenge && new DigestAuth(this.username, this.password, challenge)
            const stale = String(challenge?.stale ?? '').toLowerCase() === 'true'
            if (auth?.supported && (usedDigest === null || stale || usedDigest.nonce !== auth.nonce)) {
                await discard(response)
                this.#digest = auth
                response = await this.#fetchOnce(method, url, body, headers, timeout)
            }
        }
        if (response.status === 429 || response.status === 503) {
            await discard(response)
            throw rateLimited(this.policy.cooldownRemaining())
        }
        return response
    }

    async #fetchOnce(method, url, body, headers, timeout) {
        this.policy.beforeRequest()
        const all = { ...headers }
        if (this.username || this.password) {
            all.Authorization = this.#digest
                ? this.#digest.authorization(method, url.pathname + url.search)
                : `Basic ${Buffer.from(`${this.username}:${this.password}`, 'utf8').toString('base64')}`
        }
        let response
        try {
            response = await this.fetch(url, { method, headers: all, body, redirect: 'manual', signal: AbortSignal.timeout(timeout) })
        } catch (e) {
            throw networkError(e)
        }
        this.policy.observe(response.status, response.headers.get('retry-after'))
        return response
    }

    /** Only same-origin redirects that change nothing but a trailing slash. */
    #directoryRedirect(response, current) {
        const location = response.headers.get('location')
        let next = null
        try { next = location ? new URL(location, current) : null } catch { next = null }
        if (!next) throw httpError(response.status, 'Redirect without location')
        if (!sameOrigin(next, current) || next.username || next.search !== current.search ||
            trimSlash(next.pathname) !== trimSlash(current.pathname) || next.href === current.href) {
            throw httpError(response.status, `Server redirected the sync folder elsewhere (HTTP ${response.status})`)
        }
        return next
    }

    /**
     * The entry's name if it is a direct child of `base`, null for the directory itself.
     * Paths are compared decoded, since servers re-encode hrefs differently.
     */
    #childName(requested, base, resource) {
        let resolved
        try { resolved = new URL(resource.href, requested) } catch { return null }
        const baseSegments = decodeSegments(base.pathname)
        const segments = decodeSegments(resolved.pathname)
        const prefixMatches = baseSegments.every((s, i) => segments[i] === s)
        if (segments.length === baseSegments.length && prefixMatches) return null
        if (segments.length === baseSegments.length + 1 && prefixMatches) {
            const name = segments.at(-1)
            if (name === '.' || name === '..' || name.includes('\\') || name.includes('/')) throw protocolError('Invalid entry name')
            return name
        }
        // The directory itself under a differently normalized parent path, or an entry
        // outside the listed directory: neither is a child.
        return null
    }

    #url(path, directory = false) {
        const clean = path.replace(/^\/+|\/+$/g, '')
        if (!clean) return new URL(this.root)
        const encoded = clean.split('/').map(encodeURIComponent).join('/')
        return new URL(encoded + (directory ? '/' : ''), this.root)
    }

    #statusFailure(status, detail) {
        if (status === 429 || status === 503) return rateLimited(this.policy.cooldownRemaining())
        return httpError(status, `${detail}: HTTP ${status}`)
    }
}

const parentOf = path => (path.includes('/') ? path.slice(0, path.lastIndexOf('/')) : '')

async function discard(response) {
    try { await response.body?.cancel() } catch { /* already consumed */ }
}

async function failure(response, operation) {
    await discard(response)
    return httpError(response.status, `${operation}: HTTP ${response.status}`)
}

function networkError(e) {
    if (e instanceof SyncError) return e
    const reason = e?.name === 'TimeoutError' ? 'The server did not answer in time' : (e?.cause?.code ?? e?.code ?? e?.message ?? 'Network error')
    return new SyncError('network', `Cannot reach the server (${reason})`, { cause: e })
}

async function readBytes(response, maxBytes) {
    const chunks = []
    let size = 0
    try {
        for await (const chunk of response.body ?? []) {
            size += chunk.length
            if (size > maxBytes) {
                await discard(response)
                throw protocolError('Response too large')
            }
            chunks.push(chunk)
        }
    } catch (e) {
        throw networkError(e)
    }
    return Buffer.concat(chunks)
}

const readText = async (response, maxBytes) => (await readBytes(response, maxBytes)).toString('utf8')
