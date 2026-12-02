// HTTP Digest authentication (RFC 7616, qop=auth, MD5 / SHA-256 and their -sess forms),
// after data/sync `DigestAuth.kt`. Some NAS and Apache setups only offer Digest.
import { createHash, randomBytes } from 'node:crypto'

/** Parameters of the Digest challenge in a WWW-Authenticate header, or null. */
export function parseDigestChallenge(header) {
    if (!header) return null
    const start = /(?:^|,)\s*Digest\s+/i.exec(header)
    if (!start) return null
    let rest = header.slice(start.index + start[0].length)
    // Several challenges may share one header; stop at the next scheme.
    const next = /,\s*(?:Basic|Bearer|Negotiate|NTLM|Digest)\b(?!\s*=)/i.exec(rest)
    if (next) rest = rest.slice(0, next.index)
    const params = {}
    const pattern = /([\w-]+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^\s,]*))/g
    let match
    while ((match = pattern.exec(rest))) {
        params[match[1].toLowerCase()] = match[2] !== undefined ? match[2].replace(/\\(.)/g, '$1') : match[3]
    }
    return params
}

export class DigestAuth {
    #counter = 0

    constructor(username, password, challenge) {
        this.username = username
        this.password = password
        this.realm = challenge.realm ?? ''
        this.nonce = challenge.nonce ?? ''
        this.opaque = challenge.opaque
        this.algorithm = challenge.algorithm ?? 'MD5'
        const qops = (challenge.qop ?? '').split(',').map(s => s.trim())
        this.qop = qops.includes('auth') ? 'auth' : null
    }

    get supported() {
        return this.nonce.length > 0 && ['MD5', 'SHA-256'].includes(this.#base)
    }

    get #base() {
        return this.algorithm.toUpperCase().replace(/-SESS$/, '')
    }

    /** Authorization header for one request. `uri` is the encoded path plus query. */
    authorization(method, uri) {
        const nc = (++this.#counter).toString(16).padStart(8, '0')
        const cnonce = randomBytes(8).toString('hex')
        const h = value => createHash(this.#base === 'SHA-256' ? 'sha256' : 'md5').update(value, 'utf8').digest('hex')
        let ha1 = h(`${this.username}:${this.realm}:${this.password}`)
        if (/-SESS$/i.test(this.algorithm)) ha1 = h(`${ha1}:${this.nonce}:${cnonce}`)
        const ha2 = h(`${method}:${uri}`)
        const response = this.qop
            ? h(`${ha1}:${this.nonce}:${nc}:${cnonce}:${this.qop}:${ha2}`)
            : h(`${ha1}:${this.nonce}:${ha2}`)
        const quote = v => v.replace(/\\/g, '\\\\').replace(/"/g, '\\"')
        let header = `Digest username="${quote(this.username)}", realm="${quote(this.realm)}", ` +
            `nonce="${quote(this.nonce)}", uri="${quote(uri)}", algorithm=${this.algorithm}`
        if (this.qop) header += `, qop=${this.qop}, nc=${nc}, cnonce="${cnonce}"`
        header += `, response="${response}"`
        if (this.opaque !== undefined) header += `, opaque="${quote(this.opaque)}"`
        return header
    }
}
