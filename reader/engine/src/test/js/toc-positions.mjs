// Checks that every book format's contents entries find the section they point into, which is
// where the percentages in the contents drawer come from. Run from the repository root:
//   node reader/engine/src/test/js/toc-positions.mjs
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))
const { SectionProgress, TOCProgress } =
    await import(join(here, '../../main/assets/reader/src/progress.js'))

let failures = 0
const check = (label, actual, expected) => {
    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
        failures++
        console.error(`FAIL ${label}\n  expected ${JSON.stringify(expected)}\n  actual   ${JSON.stringify(actual)}`)
    }
}

const positions = async (sections, toc, splitHref) => {
    const progress = new TOCProgress()
    await progress.init({ toc, ids: sections.map(s => s.id), splitHref, getFragment: () => null })
    const { sectionFractions } = new SectionProgress(sections, 1500, 1600)
    const flat = items => items.flatMap(item => [item, ...flat(item.subitems ?? [])])
    return flat(toc).map(item => sectionFractions[progress.getSectionIndex(item)] ?? null)
}

// EPUB: the section id is the path in the href.
check('epub', await positions(
    [{ id: 'a.xhtml', size: 10 }, { id: 'b.xhtml', size: 30 }, { id: 'c.xhtml', size: 60 }],
    [{ href: 'a.xhtml' }, { href: 'b.xhtml#x', subitems: [{ href: 'c.xhtml' }] }, { href: 'gone.xhtml' }, {}],
    href => href?.split('#') ?? []), [0, 0.1, 0.4, null, null])

// AZW3: the id is a number and the href a position; sections without text have no id.
const fids = { 0: 0, 5: 2, 7: 3 }
check('azw3', await positions(
    [{ id: 0, size: 20 }, { linear: 'no' }, { id: 2, size: 30 }, { id: 3, size: 50 }],
    [{ href: 'kindle:pos:fid:0:off:0' }, { href: 'kindle:pos:fid:5:off:9' }, { href: 'kindle:pos:fid:7:off:0' }],
    href => [fids[href.split(':')[3]], {}]), [0, 0.2, 0.5])

// MOBI: a position past the end resolves to -1.
check('mobi', await positions(
    [{ id: 0, size: 25 }, { id: 1, size: 75 }],
    [{ href: 'filepos:3' }, { href: 'filepos:40' }, { href: 'filepos:999' }],
    href => [[25, 100].findIndex(end => end > Number(href.slice(8))), href]), [0, 0.25, null])

if (failures) process.exit(1)
console.log('toc positions: ok')
