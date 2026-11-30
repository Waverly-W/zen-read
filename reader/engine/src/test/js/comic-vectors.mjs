// Checks comic-book.js against the page-order and location vectors shared with the
// native comic reader (docs/comic-reader.md §4.3, §9.1), and zip-names.js against the
// native entry-name decoding (§4.2). Run from the repository root:
//   node reader/engine/src/test/js/comic-vectors.mjs
// The Kotlin side runs copies of the same files (reader/comic/src/test/resources);
// ComicVectorFilesTest fails when the two copies differ.
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))
const { comicPageNames, legacyComicPageNames, comicPageCFI, makeComicPageResolver } =
    await import(join(here, '../../main/assets/reader/src/comic-book.js'))
const load = name => JSON.parse(readFileSync(join(here, '../resources', name), 'utf8'))

let failures = 0
const check = (label, actual, expected) => {
    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
        failures++
        console.error(`FAIL ${label}\n  expected ${JSON.stringify(expected)}\n  actual   ${JSON.stringify(actual)}`)
    }
}

const order = load('comic-page-order.json')
for (const { name, names, expected, legacy } of order.cases) {
    check(`order: ${name}`, comicPageNames(names), expected)
    check(`legacy order: ${name}`, legacyComicPageNames(names), legacy)
}

const locations = load('comic-locations.json')
for (const { page, name, cfi } of locations.encode) check(`encode ${name}`, comicPageCFI(page, name), cfi)
const { names, pages, legacy, cases } = locations.resolve
check('resolve pages', comicPageNames(names), pages)
check('resolve legacy', legacyComicPageNames(names), legacy)
const resolve = makeComicPageResolver(pages, legacy)
for (const { cfi, expected } of cases) {
    let actual
    try { actual = resolve(cfi) } catch { actual = 'throws' }
    check(`resolve ${cfi}`, actual, expected)
}

// ZIP entry names without the UTF-8 flag (zip-names.js). Expected values are what
// ZipComicSource.decodeName gives for the same bytes: strict UTF-8 if valid, else GB18030.
const { decodeZipName } = await import(join(here, '../../main/assets/reader/src/zip-names.js'))
const hex = h => Uint8Array.from(h.match(/../g), b => parseInt(b, 16))
for (const [bytes, expected] of [
    ['b5da31bbb02f30312e706e67', '第1话/01.png'], // GBK
    ['b7e2c3e62e706e67', '封面.png'], // GBK
    ['e6bcabe794bb2f312e706e67', '漫画/1.png'], // UTF-8 without the flag
    ['c3a92e706e67', 'é.png'], // valid as both UTF-8 and GBK (茅): UTF-8 wins
    ['93fa967b8cea2e706e67', '擔杮岅.png'], // Shift-JIS 日本語: not supported, read as GB18030
    ['30312e6a7067', '01.jpg'],
]) check(`zip name ${bytes}`, decodeZipName(hex(bytes)), expected)

console.log(failures ? `${failures} failed` : 'All comic vectors pass')
process.exit(failures ? 1 : 0)
