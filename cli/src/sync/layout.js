// Remote directory layout, after data/sync `RemoteLayout.kt` (ARCHITECTURE.md §5.2):
//
//   ZenRead/v1/
//     manifest.json            format marker, written once
//     log/<sha256>.json        immutable, content-addressed record segments
//     books/<sha256>.<ext>     book files, named by the SHA-256 of their content
//     covers/<sha256>          cover images
import { protocolError } from './errors.js'

export const ROOT = 'ZenRead/v1'
export const MANIFEST = `${ROOT}/manifest.json`
export const LOG = `${ROOT}/log`
export const BOOKS = `${ROOT}/books`

export const FORMAT = 'zenread-sync'
export const SEGMENT_FORMAT = 'zenread-sync-segment'
export const VERSION = 1

const SHA256 = /^[0-9a-f]{64}$/
const SEGMENT = /^([0-9a-f]{64})\.json$/
const EXTENSION = /^[a-z0-9]{1,8}$/

export const isSha256 = value => SHA256.test(value)

/** The digest named by a segment file name, or null. */
export const segmentDigest = name => SEGMENT.exec(name)?.[1] ?? null

export const segmentPath = digest => `${LOG}/${digest}.json`

export function bookPath(hash, extension) {
    if (!isSha256(hash) || !EXTENSION.test(extension)) throw protocolError('Invalid book id')
    return `${BOOKS}/${hash}.${extension}`
}

/**
 * `BookFormat` of the app → stored extension. The terminal reader handles the reflowable
 * formats; PDF and CBZ (comics) stay app-only.
 */
export const FORMATS = Object.freeze({
    EPUB: { extension: 'epub', supported: true },
    MOBI: { extension: 'mobi', supported: true },
    FB2: { extension: 'fb2', supported: true },
    PDF: { extension: 'pdf', supported: false },
    CBZ: { extension: 'cbz', supported: false },
})
