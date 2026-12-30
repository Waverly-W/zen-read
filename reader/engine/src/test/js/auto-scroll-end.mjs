// Checks when continuous auto scroll reports the end of the book: only at the bottom of the last
// chapter, not when a step is too small to move the page. Run from the repository root:
//   node reader/engine/src/test/js/auto-scroll-end.mjs
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))
const { ContinuousSectionWindow } =
    await import(join(here, '../../main/assets/reader/src/continuous-section-window.js'))

let failures = 0
const check = (label, actual, expected) => {
    if (actual === expected) return
    failures++
    console.error(`FAIL ${label}: expected ${expected}, got ${actual}`)
}

// One chapter 1000 px high in an 800 px viewport that scrolls by whole pixels.
const open = scrollTop => {
    const container = {
        clientHeight: 800,
        top: scrollTop,
        get scrollTop() { return this.top },
        set scrollTop(value) { this.top = Math.round(value) },
        getBoundingClientRect: () => ({ top: 0 }),
    }
    const element = { getBoundingClientRect: () => ({ top: -container.top, height: 1000 }) }
    const entry = { index: 0, ready: true, view: { element } }
    const window = Object.create(ContinuousSectionWindow.prototype)
    return Object.assign(window, { container, sections: [{ load() {} }], entries: new Map([[0, entry]]),
        current: entry, closed: false, busy: false, scrolling: 0, maxViews: 9, track() {}, updateTail() {} })
}

check('a step that rounds away', await open(100).autoScrollBy(.2), 0)
check('a step that moves', await open(100).autoScrollBy(3), 3)
check('the last pixels', await open(198).autoScrollBy(5), 2)
check('the bottom', await open(200).autoScrollBy(.2), 'end')

if (failures) process.exit(1)
console.log('auto-scroll-end: ok')
