// Checks comic-book.js against the page-order and location vectors shared with the
// native comic reader (docs/comic-reader.md §4.3, §9.1). Run from the repository root:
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

console.log(failures ? `${failures} failed` : 'All comic vectors pass')
process.exit(failures ? 1 : 0)
