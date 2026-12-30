// Checks custom-highlight.js without a browser: the matcher that runs in the worker, the built-in
// patterns (shared with HighlightRulePatternsTest through highlight-rules.json), and what is painted
// over a minimal document. Run from the repository root:
//   node reader/engine/src/test/js/custom-highlight.mjs
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))
const { matcherSource, matchRules, previewHighlight, startsInside, applyCustomHighlights,
  clearCustomHighlights, customHighlightsStale, restyleCustomHighlights } =
    await import(join(here, '../../main/assets/reader/src/custom-highlight.js'))
const vectors = JSON.parse(readFileSync(join(here, '../resources/highlight-rules.json'), 'utf8'))

let failures = 0
const check = (label, actual, expected) => {
    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
        failures++
        console.error(`FAIL ${label}\n  expected ${JSON.stringify(expected)}\n  actual   ${JSON.stringify(actual)}`)
    }
}

// A Worker that runs the matcher in this thread; `hang` stops before the named rule, like a
// regular expression that never returns.
let hang = -1
globalThis.Worker = class {
    postMessage(data) {
        const self = { postMessage: message => {
            if (hang >= 0 && (message.done || message.rule >= hang)) return
            queueMicrotask(() => { if (!this.stopped) this.onmessage({ data: message }) })
        } }
        new Function('self', matcherSource)(self)
        self.onmessage({ data })
    }
    terminate() { this.stopped = true }
}

const found = async (pattern, text, scope = 'all', title = false) =>
    (await matchRules([{ pattern, scope }], [{ text, title }])).matches.map(([, , a, b]) => text.slice(a, b))

// The built-in patterns are valid with the `u` flag and mean the same as in Kotlin.
for (const [text, expected] of vectors.dialogue)
    check(`dialogue ${text}`, await found(vectors.patterns.dialogue, text), expected)
for (const [text, expected] of vectors.authorNotes)
    check(`author's note ${text}`, await found(vectors.patterns.authorNotes, text), expected)
for (const [i, { text, found: expected }] of vectors.words.entries())
    check(`words ${text}`, await found(vectors.patterns.words[i], text), expected)

// Matcher: scopes, empty matches, invalid patterns, the cap.
check('title scope', await found('a', 'a', 'title', false), [])
check('body scope', await found('a', 'a', 'body', true), [])
check('empty matches', await found('b*', '😀ab'), ['b'])
const mixed = await matchRules([{ pattern: '(' }, { pattern: 'a' }], [{ text: 'a' }])
check('an invalid rule does not stop the others', mixed.matches, [[1, 0, 0, 1]])
check('its reason is kept', typeof mixed.invalid[0], 'string')
const many = await matchRules([{ pattern: 'a' }, { pattern: 'b' }], [{ text: 'ab'.repeat(3000) }])
check('cap', [many.matches.length, many.limited], [2000, true])
hang = 1
const slow = await matchRules([{ pattern: 'a' }, { pattern: 'b' }], [{ text: 'ab' }], { timeout: 20 })
check('rules before a slow one keep their matches', [slow.matches, slow.timeout], [[[0, 0, 0, 1]], true])
hang = -1

// Editor preview: offsets count across lines, and each line is a paragraph.
check('preview', await previewHighlight('^.', 'ab\ncd'), { matches: [[0, 1], [3, 4]], error: null, timeout: false })
check('preview error', (await previewHighlight('(', 'ab')).error, 'Unterminated group')

// startsInside: null is the whole document, false none of it, else a range to start at.
const at = position => ({ position, compareBoundaryPoints: (_, other) => Math.sign(position - other.position) })
check('start', [startsInside(at(5), null), startsInside(at(5), false), startsInside(at(5), at(5)),
    startsInside(at(4), at(5)), startsInside(at(6), at(5))], [true, false, true, false, true])

// Painting over a document of one <p> per string.
const makeDoc = texts => {
    const html = { localName: 'html', getAttribute: () => null, matches: () => false }
    const body = { localName: 'body', parentElement: html, getAttribute: () => null, matches: () => false }
    const nodes = texts.map(data => {
        const p = { localName: 'p', parentElement: body, getAttribute: () => null, matches: () => false }
        p.closest = selector => selector.startsWith('h1,h2,h3,h4,h5,h6,[role="heading"],p') ? p : null
        return { data, parentElement: p, isConnected: true }
    })
    const styles = []
    return {
        nodes, styles, body,
        head: { append: style => styles.push(style) },
        defaultView: {
            CSS: { highlights: new Map() }, Highlight: class extends Set {},
            addEventListener() {}, removeEventListener() {},
            getComputedStyle: () => ({ display: 'block', visibility: 'visible' }),
        },
        createTreeWalker: () => { let i = 0; return { nextNode: () => nodes[i++] ?? null } },
        createRange: () => ({
            setStart(node, offset) { this.start = [nodes.indexOf(node), offset] },
            setEnd(node, offset) { this.end = [nodes.indexOf(node), offset] },
            compareBoundaryPoints(_, other) { return this.start[0] - other.start[0] || this.start[1] - other.start[1] },
        }),
        createElement: () => {
            const values = {}
            return {
                style: { set cssText(text) { for (const d of text.split(';')) { const [k, v] = d.split(':'); values[k] = v } },
                    getPropertyValue: name => values[name] ?? '' },
                remove() { styles.splice(styles.indexOf(this), 1) },
            }
        },
    }
}
const painted = doc => [...doc.defaultView.CSS.highlights.values()].map(h => [...h].map(r => [r.start, r.end]))
const doc = makeDoc(['林远来了', '林远走了'])
const rule = { pattern: '林远', scope: 'all', css: 'color:red', from: 'cfi' }
await applyCustomHighlights(doc, [rule])
check('a start that cannot be placed paints nothing', painted(doc), [[]])
await applyCustomHighlights(doc, [rule], { startOf: () => ({ start: [1, 0] }) })
check('only from the start on', painted(doc), [[[[1, 0], [1, 2]]]])
await applyCustomHighlights(doc, [{ ...rule, from: undefined }, { pattern: '来', css: 'color:blue' }])
check('two rules', painted(doc), [[[[0, 0], [0, 2]], [[1, 0], [1, 2]]], [[[0, 2], [0, 3]]]])
check('one style element', doc.styles.length, 1)

check('restyle needs the same matches', restyleCustomHighlights(doc, [{ ...rule, css: 'color:green' }]), false)
const before = painted(doc)
check('restyle', restyleCustomHighlights(doc, [{ ...rule, from: undefined, css: 'color:green' }, { pattern: '来', css: 'color:blue' }]), true)
check('restyle keeps the matches', painted(doc), before)
check('restyle changes the color', doc.styles[0].textContent.includes('color:green'), true)

check('not stale', customHighlightsStale(doc), false)
doc.nodes[0].isConnected = false
check('stale once a text node is replaced', customHighlightsStale(doc), true)
doc.nodes[0].isConnected = true

// The old highlights stay until the new ones are ready; a newer call wins.
const first = applyCustomHighlights(doc, [{ pattern: '来', css: 'color:red' }])
check('no gap', painted(doc), before)
await Promise.all([first, applyCustomHighlights(doc, [{ pattern: '走', css: 'color:red' }])])
check('the newer rules win', painted(doc), [[[[1, 2], [1, 3]]]])
clearCustomHighlights(doc)
check('clear', [painted(doc), doc.styles.length], [[], 0])

if (failures) process.exit(1)
console.log('custom-highlight: ok')
