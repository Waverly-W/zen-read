// PROPFIND multistatus parsing, after data/sync `WebDavXml.kt` and `XmlSupport.kt`.
import { XMLParser } from 'fast-xml-parser'
import { protocolError } from '../sync/errors.js'

/** Requests only what the sync engine needs; less work for large directories. */
export const PROPFIND_BODY =
    '<?xml version="1.0" encoding="utf-8"?>' +
    '<d:propfind xmlns:d="DAV:"><d:prop>' +
    '<d:resourcetype/><d:getcontentlength/><d:getetag/><d:getlastmodified/>' +
    '</d:prop></d:propfind>'

const parser = new XMLParser({
    // Servers use any prefix (d:, D:, lp1:) or none; match by local name like the app does.
    removeNSPrefix: true,
    ignoreAttributes: true,
    parseTagValue: false,
    trimValues: true,
    processEntities: true,
    isArray: name => name === 'response' || name === 'propstat',
})

const text = value => {
    if (value === undefined || value === null) return null
    if (typeof value === 'object') return value['#text'] !== undefined ? String(value['#text']).trim() : ''
    return String(value).trim()
}

/** `HTTP/1.1 200 OK` → 200. */
export const statusCode = line => {
    const match = /\b(\d{3})\b/.exec(line ?? '')
    return match ? Number(match[1]) : null
}

/**
 * One entry per `<response>`, with properties from its 200 propstats only:
 * {href, status, isCollection, contentLength, etag, lastModified, hasProperties}.
 */
export function parseMultistatus(body) {
    // WebDAV responses never need a DTD; without one there are no entities to expand.
    if (/<!doctype/i.test(body)) throw protocolError('XML response declares a DTD')
    let doc
    try {
        doc = parser.parse(body, true)
    } catch {
        throw protocolError('Malformed XML response')
    }
    const root = doc?.multistatus
    if (root === undefined) throw protocolError('Not a WebDAV multistatus response')
    const responses = typeof root === 'object' && root ? root.response ?? [] : []
    return responses.map(response => {
        const href = text(response.href)
        if (!href) throw protocolError('WebDAV response without href')
        const props = (response.propstat ?? [])
            .filter(p => statusCode(text(p.status)) === 200)
            .map(p => p.prop)
            .filter(p => p && typeof p === 'object')
        const prop = name => {
            for (const p of props) if (p[name] !== undefined) return text(p[name])
            return null
        }
        const length = prop('getcontentlength')
        const modified = prop('getlastmodified')
        const parsedDate = modified ? Date.parse(modified) : NaN
        return {
            href,
            status: response.status !== undefined ? statusCode(text(response.status)) : null,
            isCollection: props.some(p => p.resourcetype && typeof p.resourcetype === 'object' && 'collection' in p.resourcetype),
            contentLength: length && /^\d+$/.test(length) ? Number(length) : null,
            etag: prop('getetag') || null,
            lastModified: Number.isNaN(parsedDate) ? null : parsedDate,
            hasProperties: props.length > 0,
        }
    })
}

/** The `rel="next"` target of an RFC 8288 Link header (Jianguoyun paginates listings). */
export function nextLink(header) {
    if (!header) return null
    return /<([^>]+)>\s*;[^,]*\brel\s*=\s*"?next"?/i.exec(header)?.[1] ?? null
}
