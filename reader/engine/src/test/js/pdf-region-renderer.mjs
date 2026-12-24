// Checks the PDF renderer that hands its canvas over (pdf-region-renderer.js `handOver`) and the
// page-turn speed scale. Run from the repository root:
//   node reader/engine/src/test/js/pdf-region-renderer.mjs
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const src = join(dirname(fileURLToPath(import.meta.url)), '../../main/assets/reader/src')
const { createPdfRegionRenderer } = await import(join(src, 'pdf-region-renderer.js'))
const { turnDuration } = await import(join(src, 'reader-motion.js'))

let failures = 0
const check = (label, actual, expected) => {
    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
        failures++
        console.error(`FAIL ${label}\n  expected ${JSON.stringify(expected)}\n  actual   ${JSON.stringify(actual)}`)
    }
}

// A page drawn in three slices, like pdf.js: `onContinue` decides when the next one runs.
const canvases = []
let slices = 0
const pdf = {
    numPages: 3,
    getPage: async () => ({
        getViewport: ({ scale, rotation = 0 }) => ({ width: 100 * scale, height: 200 * scale, scale, rotation }),
        render: () => {
            let cancel
            const task = { onContinue: null, cancel: () => cancel(new Error('cancelled')) }
            task.promise = new Promise((resolve, reject) => {
                cancel = reject
                let left = 3
                const slice = () => { slices++; if (--left) task.onContinue(slice); else resolve() }
                queueMicrotask(() => task.onContinue(slice))
            })
            return task
        },
    }),
}
const createCanvas = () => {
    const canvas = { width: 1, height: 1, getContext: () => ({}) }
    canvases.push(canvas)
    return canvas
}
const renderer = createPdfRegionRenderer(pdf, { handOver: true, createCanvas, encode: () => { throw new Error('encoded') } })
const request = { page: 0, width: 300, height: 600 }

const first = await renderer.render(request)
check('the canvas is handed over as drawn', [first.canvas === canvases[0], first.canvas.width, first.canvas.height], [true, 300, 600])
const second = await renderer.render(request)
check('the same request draws a canvas of its own', second.canvas !== first.canvas, true)

// Other work gets a turn between the slices.
let turns = 0
const timer = setInterval(() => turns++, 0)
await renderer.render({ ...request, page: 1 })
clearInterval(timer)
check('drawing leaves gaps', turns > 0, true)

// A cancelled page frees its canvas and does not draw on.
const controller = new AbortController(), before = slices
const cancelled = renderer.render({ ...request, page: 2 }, { signal: controller.signal }).then(() => 'drawn', error => error.name)
controller.abort()
check('a cancelled request rejects', await cancelled, 'AbortError')
check('a cancelled request draws nothing', slices - before, 0)
check('canvases handed over stay intact', [first.canvas.width, second.canvas.width], [300, 300])

const speed = value => turnDuration({ getAttribute: () => value }, 250)
check('turn durations', [speed('1.8'), speed('1'), speed('0.3'), speed(null), speed('0'), speed('x'), speed('9')],
    [450, 250, 75, 250, 250, 250, 250])

if (failures) process.exit(1)
console.log('pdf region renderer: ok')
