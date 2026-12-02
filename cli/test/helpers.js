import { createHash } from 'node:crypto'
import { mkdtemp, rm } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'

export const sha256 = bytes => createHash('sha256').update(bytes).digest('hex')

export async function tempDir(t) {
    const dir = await mkdtemp(path.join(os.tmpdir(), 'zenread-test-'))
    t.after(() => rm(dir, { recursive: true, force: true }))
    return dir
}

/** Writes `ZenRead/v1/manifest.json` the way the app does. */
export function putManifest(server, version = 1) {
    server.put('ZenRead/v1/manifest.json', JSON.stringify({ format: 'zenread-sync', version, createdAt: 1764200000000 }))
}

/** Publishes a segment the way the app's SegmentLog does; returns its file name. */
export function putSegment(server, records, { device = 'phone', createdAt = 1764200000000 } = {}) {
    const bytes = Buffer.from(JSON.stringify({ format: 'zenread-sync-segment', version: 1, device, createdAt, records }))
    const digest = sha256(bytes)
    server.put(`ZenRead/v1/log/${digest}.json`, bytes)
    return `${digest}.json`
}

export const bookRecord = (id, title, { format = 'EPUB', updatedAt = 1764200000000, author = '某某', device = 'phone' } = {}) =>
    ({ kind: 'book', id, updatedAt, device, deleted: false, data: { title, author, format, createdAt: updatedAt } })

export const progress = (id, location, value, updatedAt, device = 'phone') =>
    ({ kind: 'progress', id, updatedAt, device, deleted: false, data: { location, progress: value } })

/** A book file in the cloud; returns its id (SHA-256). */
export function putBook(server, content, extension = 'epub') {
    const id = sha256(Buffer.from(content))
    server.put(`ZenRead/v1/books/${id}.${extension}`, content)
    return id
}

/** Readable records of every segment in the cloud, merged by key (latest per key wins by updatedAt). */
export function cloudRecords(server) {
    const out = []
    for (const name of server.list('ZenRead/v1/log/')) out.push(...JSON.parse(server.get(name).toString()).records)
    return out
}

/**
 * A small EPUB: chapters = [[title, bodyHtml]]. TOC entries may carry a fragment:
 * toc = [[label, href]]. Deterministic bytes (fixed zip times).
 */
export async function makeEpub(chapters, { title = '样例书', toc } = {}) {
    const { zipSync, strToU8 } = await import('fflate')
    const xhtml = (t, b) => `<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${t}</title></head><body><h2>${t}</h2>${b}</body></html>`
    const entries = toc ?? chapters.map(([t], i) => [t, `text/${i}.xhtml`])
    const files = {
        mimetype: strToU8('application/epub+zip'),
        'META-INF/container.xml': strToU8('<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'),
        'OEBPS/content.opf': strToU8(`<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">t</dc:identifier><dc:title>${title}</dc:title><dc:language>zh</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>${chapters.map((_, i) => `<item id="c${i}" href="text/${i}.xhtml" media-type="application/xhtml+xml"/>`).join('')}</manifest><spine>${chapters.map((_, i) => `<itemref idref="c${i}"/>`).join('')}</spine></package>`),
        'OEBPS/nav.xhtml': strToU8(`<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>${entries.map(([t, href]) => `<li><a href="${href}">${t}</a></li>`).join('')}</ol></nav></body></html>`),
    }
    chapters.forEach(([t, b], i) => { files[`OEBPS/text/${i}.xhtml`] = strToU8(xhtml(t, b)) })
    return Buffer.from(zipSync(files, { mtime: new Date('2000-01-01T00:00:00Z') }))
}

export const QIANZIWEN = '天地玄黄，宇宙洪荒。日月盈昃，辰宿列张。寒来暑往，秋收冬藏。闰余成岁，律吕调阳。云腾致雨，露结为霜。金生丽水，玉出昆冈。'
