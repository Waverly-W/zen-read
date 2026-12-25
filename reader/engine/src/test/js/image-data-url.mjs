// Checks that a picture held in a book reaches the app as a `data:image/` URL, whatever type its
// blob has: resources from an EPUB's archive and MOBI6 pictures have none. Run from the
// repository root:
//   node reader/engine/src/test/js/image-data-url.mjs
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))
// Node has no FileReader; like a browser's, it names an untyped blob application/octet-stream.
globalThis.FileReader = class {
    async readAsDataURL(blob) {
        const base64 = Buffer.from(await blob.arrayBuffer()).toString('base64')
        this.result = `data:${blob.type || 'application/octet-stream'};base64,${base64}`
        this.onload()
    }
}
const { imageDataUrl } = await import(join(here, '../../main/assets/reader/src/image-gallery.js'))

let failures = 0
const check = async (label, bytes, type, expected) => {
    const url = await imageDataUrl(new Blob([Buffer.from(bytes, 'latin1')], { type }))
    const base64 = Buffer.from(bytes, 'latin1').toString('base64')
    if (url !== `data:${expected};base64,${base64}`) {
        failures++
        console.error(`FAIL ${label}: expected ${expected}, got ${url.slice(0, 60)}`)
    }
}

const PICTURES = {
    'image/jpeg': '\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01',
    'image/png': '\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR',
    'image/gif': 'GIF89a\x01\x00\x01\x00\x80\x00',
    // A length with a line break in it: the pattern must not stop there.
    'image/webp': 'RIFF\n\xe8\x00\rWEBPVP8 ',
    'image/avif': '\x00\x00\x00\x20ftypavif\x00\x00',
    'image/heic': '\x00\x00\x00\x18ftypheic\x00\x00',
    'image/bmp': 'BM\x46\x00\x00\x00\x00\x00\x00\x00',
}
for (const [type, bytes] of Object.entries(PICTURES)) {
    await check(`${type} without a type`, bytes, '', type)
    await check(`${type} as fetched`, bytes, 'text/plain', type)
}
// A type the book gives is kept, and what is not a picture does not become one.
await check('typed svg', '<svg xmlns="http://www.w3.org/2000/svg"/>', 'image/svg+xml', 'image/svg+xml')
await check('text', 'Not a picture', 'text/plain', 'text/plain')
await check('short', '', 'text/plain', 'text/plain')

if (failures) process.exit(1)
console.log('image-data-url: ok')
