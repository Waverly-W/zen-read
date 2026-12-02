// An in-memory WebDAV server for tests, with switches for the quirks real servers have.
import { createHash } from 'node:crypto'
import { createServer } from 'node:http'

const xmlEscape = s => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
const md5 = s => createHash('md5').update(s).digest('hex')

/**
 * @param {{mount?: string, auth?: 'none'|'basic'|'digest', user?: string, pass?: string,
 *          move?: boolean, pageSize?: number, absoluteHrefs?: boolean}} options
 */
export async function startFakeWebDav(options = {}) {
    const mount = options.mount ?? '/dav/'
    const state = {
        files: new Map(), // path (decoded, relative to mount) → {bytes, modified}
        dirs: new Set(['']),
        requests: [], // "METHOD path"
        move: options.move ?? true,
        /** (req) → {status, headers?} to answer instead, or undefined. */
        intercept: null,
    }
    const auth = options.auth ?? 'basic'
    const user = options.user ?? 'reader'
    const pass = options.pass ?? 'secret'

    const relative = pathname => {
        const decoded = decodeURIComponent(pathname)
        if (!decoded.startsWith(mount) && `${decoded}/` !== mount) return null
        return decoded.slice(mount.length).replace(/\/+$/, '')
    }
    const href = (rel, isDir) => {
        const encoded = mount + rel.split('/').filter(Boolean).map(encodeURIComponent).join('/') + (isDir && rel ? '/' : '')
        return options.absoluteHrefs ? `http://127.0.0.1:${port}${encoded}` : encoded
    }
    const parent = rel => (rel.includes('/') ? rel.slice(0, rel.lastIndexOf('/')) : '')

    function authorized(req) {
        const header = req.headers.authorization ?? ''
        if (auth === 'none') return true
        if (auth === 'basic') return header === `Basic ${Buffer.from(`${user}:${pass}`).toString('base64')}`
        const params = Object.fromEntries([...header.matchAll(/(\w+)=(?:"([^"]*)"|([^\s,]+))/g)].map(m => [m[1], m[2] ?? m[3]]))
        if (!header.startsWith('Digest ') || params.username !== user || params.nonce !== 'n0nce') return false
        const ha1 = md5(`${user}:test:${pass}`)
        const ha2 = md5(`${req.method}:${params.uri}`)
        return params.response === md5(`${ha1}:n0nce:${params.nc}:${params.cnonce}:${params.qop}:${ha2}`)
    }

    function propEntry(rel, isDir) {
        const file = state.files.get(rel)
        const props = isDir
            ? '<D:resourcetype><D:collection/></D:resourcetype>'
            : `<D:resourcetype/><D:getcontentlength>${file.bytes.length}</D:getcontentlength>` +
              `<D:getetag>"${md5(file.bytes)}"</D:getetag><D:getlastmodified>${new Date(file.modified).toUTCString()}</D:getlastmodified>`
        return `<D:response><D:href>${xmlEscape(href(rel, isDir))}</D:href><D:propstat><D:prop>${props}</D:prop>` +
            '<D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>'
    }

    const children = rel => {
        const prefix = rel ? `${rel}/` : ''
        const names = new Map()
        for (const dir of state.dirs) if (dir !== rel && dir.startsWith(prefix) && !dir.slice(prefix.length).includes('/')) names.set(dir, true)
        for (const file of state.files.keys()) if (file.startsWith(prefix) && !file.slice(prefix.length).includes('/')) names.set(file, false)
        return [...names.entries()].sort(([a], [b]) => (a < b ? -1 : 1))
    }

    const server = createServer(async (req, res) => {
        const chunks = []
        for await (const chunk of req) chunks.push(chunk)
        const body = Buffer.concat(chunks)
        const url = new URL(req.url, 'http://localhost')
        const rel = relative(url.pathname)
        state.requests.push(`${req.method} ${rel ?? url.pathname}`)
        const send = (status, headers = {}, payload = '') => {
            res.writeHead(status, headers)
            res.end(payload)
        }
        const override = state.intercept?.(req, rel)
        if (override) return send(override.status, override.headers ?? {})
        if (!authorized(req)) {
            const challenge = auth === 'digest' ? 'Digest realm="test", nonce="n0nce", qop="auth", algorithm=MD5' : 'Basic realm="test"'
            return send(401, { 'WWW-Authenticate': challenge })
        }
        if (rel === null) return send(404)
        switch (req.method) {
            case 'PROPFIND': {
                const isDir = state.dirs.has(rel)
                if (!isDir && !state.files.has(rel)) return send(404)
                if (isDir && options.redirectDirs && !url.pathname.endsWith('/')) return send(301, { Location: `${url.pathname}/` })
                let entries = [propEntry(rel, isDir)]
                let link = {}
                if (isDir && req.headers.depth === '1') {
                    let all = children(rel)
                    const page = Number(url.searchParams.get('page') ?? 0)
                    if (options.pageSize) {
                        const slice = all.slice(page * options.pageSize, (page + 1) * options.pageSize)
                        if ((page + 1) * options.pageSize < all.length) link = { Link: `<${url.pathname}?page=${page + 1}>; rel="next"` }
                        if (page > 0) entries = []
                        all = slice
                    }
                    entries.push(...all.map(([name, dir]) => propEntry(name, dir)))
                }
                return send(207, { 'Content-Type': 'application/xml; charset=utf-8', ...link },
                    `<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">${entries.join('')}</D:multistatus>`)
            }
            case 'GET': {
                const file = state.files.get(rel)
                return file ? send(200, { 'Content-Length': file.bytes.length }, file.bytes) : send(404)
            }
            case 'PUT':
                if (!state.dirs.has(parent(rel))) return send(409)
                state.files.set(rel, { bytes: body, modified: Date.now() })
                return send(201)
            case 'MKCOL':
                if (state.dirs.has(rel) || state.files.has(rel)) return send(405)
                if (!state.dirs.has(parent(rel))) return send(409)
                state.dirs.add(rel)
                return send(201)
            case 'MOVE': {
                if (!state.move) return send(405)
                const to = relative(new URL(req.headers.destination).pathname)
                const file = state.files.get(rel)
                if (!file || to === null) return send(404)
                if (!state.dirs.has(parent(to))) return send(409)
                state.files.delete(rel)
                state.files.set(to, file)
                return send(201)
            }
            case 'DELETE':
                if (state.files.delete(rel)) return send(204)
                if (state.dirs.has(rel)) {
                    for (const d of [...state.dirs]) if (d === rel || d.startsWith(`${rel}/`)) state.dirs.delete(d)
                    for (const f of [...state.files.keys()]) if (f.startsWith(`${rel}/`)) state.files.delete(f)
                    return send(204)
                }
                return send(404)
            default:
                return send(405)
        }
    })
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
    const { port } = server.address()

    return {
        ...state,
        get requests() { return state.requests },
        set intercept(fn) { state.intercept = fn },
        set move(value) { state.move = value },
        url: `http://127.0.0.1:${port}${mount.split('/').map(encodeURIComponent).join('/')}`,
        user,
        pass,
        /** Puts a file (and its parent directories) directly into the store. */
        put(rel, bytes, modified = Date.now()) {
            const parts = rel.split('/')
            for (let i = 1; i < parts.length; i++) state.dirs.add(parts.slice(0, i).join('/'))
            state.files.set(rel, { bytes: Buffer.from(bytes), modified })
        },
        get(rel) {
            return state.files.get(rel)?.bytes ?? null
        },
        list(prefix) {
            return [...state.files.keys()].filter(k => k.startsWith(prefix)).sort()
        },
        close: () => new Promise(resolve => { server.closeAllConnections(); server.close(resolve) }),
    }
}
