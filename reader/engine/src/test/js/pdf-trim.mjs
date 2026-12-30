// 「裁掉白边」 (docs/pdf-reflow.md §1) in the whole reader: with the pages cropped, the text layer,
// highlights, search hits, links and the selection still lie on the drawn words, in one-page and
// two-page view, zoomed and at night. Run from the repository root (see browser-reader.mjs):
//   node reader/engine/src/test/js/pdf-trim.mjs
import assert from 'node:assert/strict'
import { withBrowser } from './browser-reader.mjs'
import { widenCrop } from '../../main/assets/reader/src/pdf-reading-layout.js'

assert.ok(Math.abs(widenCrop({ x: .4, y: .1, width: .2, height: .1 }).x - .2) < 1e-9)
assert.equal(widenCrop({ x: .05, y: .1, width: .2, height: .1 }).x, 0)
assert.ok(Math.abs(widenCrop({ x: .8, y: .1, width: .1, height: .1 }).x - .4) < 1e-9)

// As PdfReading.kt sends it.
const layout = trim => ({ version: 1, ...(trim ? { all: { autoCrop: true, autoMargin: .015 } } : {}), pages: {} })
const answer = trim => ({ onPdfReadingSettings: { enabled: trim, layout: layout(trim) } })

const words = n => Array.from({ length: n }, (_, i) => `word${i}`).join(' ')
const page = n => `<section><p>${words(90)}</p><p>Before <b id="m">MARK${n}</b> after. <a href="https://example.com/${n}">LINK${n}</a> ${words(120)}</p></section>`
const html = `<style>@page { size: 210mm 297mm; margin: 32mm 38mm } body { font: 12pt/1.5 serif; margin: 0 }
  section { break-after: page } b { color: #f00 } a { color: #00f }</style>
  ${[1, 2, 3, 4].map(page).join('')}<section style="text-align: center; font-size: 20pt">Title</section>`

/** In the page: where MARKn is, by the text layer and by the red pixels of the screenshot. */
const inPage = () => {
  const frames = () => reader.view.renderer.getContents()
  const find = text => {
    for (const { doc, index } of frames()) {
      const walker = doc.createTreeWalker(doc.querySelector('.textLayer'), 4)
      for (let n = walker.nextNode(); n; n = walker.nextNode()) {
        const at = n.data.indexOf(text)
        if (at < 0) continue
        const range = doc.createRange()
        range.setStart(n, at); range.setEnd(n, at + text.length)
        return { doc, index, range }
      }
    }
  }
  const onScreen = (doc, r) => {
    const a = doc.pdfClientPoint(r.left, r.top), b = doc.pdfClientPoint(r.right, r.bottom)
    return { left: a.x, top: a.y, right: b.x, bottom: b.y }
  }
  window.t = {
    find,
    rect: text => { const { doc, range } = find(text); return onScreen(doc, range.getBoundingClientRect()) },
    cfi: text => { const { index, range } = find(text); return reader.view.getCFI(index, range) },
    marks: () => frames().flatMap(({ doc, overlayer }) => [...overlayer.element.querySelectorAll('rect,path')]
      .map(el => onScreen(doc, el.getBoundingClientRect())).filter(r => r.right > r.left)),
    link: () => { const { doc } = frames()[0]; return onScreen(doc, doc.querySelector('.annotationLayer a').getBoundingClientRect()) },
    page: () => reader.view.renderer.index,
    settle: () => new Promise(resolve => setTimeout(resolve, 900)),
  }
}

/** The box around the pixels where [test] holds, in CSS px. */
const ink = async (browser, tab, kind) => {
  const shot = (await tab.screenshot()).toString('base64')
  const helper = await browser.newPage()
  try {
    return await helper.evaluate(async ({ shot, kind }) => {
      const image = new Image()
      image.src = `data:image/png;base64,${shot}`
      await image.decode()
      const canvas = new OffscreenCanvas(image.width, image.height), context = canvas.getContext('2d')
      context.drawImage(image, 0, 0)
      const { data, width, height } = context.getImageData(0, 0, image.width, image.height)
      const test = { red: (r, g, b) => r > 170 && g < 110 && b < 110, cyan: (r, g, b) => r < 110 && g > 170 && b > 170,
        ink: (r, g, b) => r + g + b < 380 }[kind]
      const box = { left: width, top: height, right: 0, bottom: 0 }
      for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
        const i = (y * width + x) * 4
        if (!test(data[i], data[i + 1], data[i + 2])) continue
        box.left = Math.min(box.left, x); box.right = Math.max(box.right, x + 1)
        box.top = Math.min(box.top, y); box.bottom = Math.max(box.bottom, y + 1)
      }
      return box
    }, { shot, kind })
  } finally { await helper.close() }
}
const covers = (rect, box, what) => assert.ok(
  Math.abs(Math.max(0, rect.left) - box.left) <= 3 && Math.abs(rect.right - box.right) <= 3 && rect.top <= box.top + 3 && rect.bottom >= box.bottom - 3,
  `${what}: ${JSON.stringify({ rect, box })}`)

await withBrowser('pdf-trim', async ({ browser, pdf, open }) => {
  const bytes = await pdf(html)
  const tab = await open(bytes, 'pdf', { answers: answer(false) })
  await tab.evaluate(inPage)
  await tab.evaluate(async () => { await reader.view.goTo('epubcfi(/6/4)'); await t.settle() })
  const whole = await tab.evaluate(() => ({ page: t.page(), rect: t.rect('MARK2'), cfi: t.cfi('MARK2') }))
  assert.equal(whole.page, 1)
  covers(whole.rect, await ink(browser, tab, 'red'), 'whole page')
  const before = await ink(browser, tab, 'ink')

  // On, live: same page, larger text, nothing reported as a page turn.
  const on = await tab.evaluate(async layout => {
    const since = window.events.length
    const ok = await window.setPdfReadingLayout(layout, true)
    await t.settle()
    return { ok, page: t.page(), rect: t.rect('MARK2'), cfi: t.cfi('MARK2'),
      actions: window.events.slice(since).filter(e => e.name === 'onRelocated' && e.value.readingAction).length }
  }, layout(true))
  assert.equal(on.ok, true)
  assert.equal(on.page, 1)
  assert.equal(on.cfi, whole.cfi, 'positions do not depend on the crop')
  assert.equal(on.actions, 0)
  const width = r => r.right - r.left
  assert.ok(width(on.rect) > width(whole.rect) * 1.3, `larger text: ${width(whole.rect)} -> ${width(on.rect)}`)
  covers(on.rect, await ink(browser, tab, 'red'), 'cropped')
  const after = await ink(browser, tab, 'ink')
  assert.ok(before.left > 60 && after.left < 20 && after.right > 380, JSON.stringify({ before, after }))

  // A highlight, a search hit, a link.
  const marks = await tab.evaluate(async cfi => {
    await reader.addAnnotation({ id: 1, value: cfi, type: 'highlight', color: 'ffcc00', note: '' })
    return { marks: t.marks(), rect: t.rect('MARK2'), link: t.link(), linkText: t.rect('LINK2') }
  }, on.cfi)
  assert.equal(marks.marks.length, 1)
  covers(marks.marks[0], { ...marks.rect, top: marks.marks[0].top, bottom: marks.marks[0].bottom }, 'highlight')
  assert.ok(marks.marks[0].top < marks.rect.bottom && marks.marks[0].bottom > marks.rect.top)
  assert.ok(Math.abs(marks.link.left - marks.linkText.left) < 4 && Math.abs(marks.link.right - marks.linkText.right) < 4, JSON.stringify(marks))
  const hit = await tab.evaluate(async () => {
    await window.search('MARK3', { scope: 'book', matchCase: false, matchDiacritics: false, matchWholeWords: false, requestId: 1 })
    const cfi = window.events.filter(e => e.name === 'onSearch').flatMap(e => e.value.subitems ?? [])[0]?.cfi
    await window.goToSearchResult(cfi); await t.settle()
    return { page: t.page(), rect: t.rect('MARK3'), marks: t.marks() }
  })
  assert.equal(hit.page, 2)
  covers(hit.rect, await ink(browser, tab, 'red'), 'after a search hit')
  assert.ok(hit.rect.left >= 0 && hit.rect.right <= 400 && hit.rect.top >= 0 && hit.rect.bottom <= 700)

  // Selecting the word: the host is told where it is on screen (the menu goes there).
  await tab.evaluate(() => {
    const { doc, range } = t.find('MARK3')
    doc.getSelection().removeAllRanges()
    doc.getSelection().addRange(range)
    window.showContextMenu()
  })
  await tab.waitForFunction(() => window.events.some(e => e.name === 'onSelectionEnd'))
  const selection = await tab.evaluate(() => window.events.findLast(e => e.name === 'onSelectionEnd').value)
  assert.equal(selection.text, 'MARK3')
  assert.ok(Math.abs(selection.pos.left * 400 - hit.rect.left) < 3 && Math.abs(selection.pos.top * 700 - hit.rect.top) < 6, JSON.stringify({ selection, hit }))
  await tab.evaluate(() => window.clearSelection())

  // Pinch zoom, then back; night colours.
  await tab.evaluate(async () => { window.zoomPdfReadingView(1.6); await t.settle() })
  covers(await tab.evaluate(() => t.rect('MARK3')), await ink(browser, tab, 'red'), 'zoomed')
  await tab.evaluate(async () => { window.zoomPdfReadingView(1, true); window.changeStyle({ readingNightMode: true }); await t.settle() })
  covers(await tab.evaluate(() => t.rect('MARK3')), await ink(browser, tab, 'cyan'), 'night')
  await tab.evaluate(async () => { window.changeStyle({ readingNightMode: false }); await t.settle() })

  // A nearly empty page is not blown up.
  const title = await tab.evaluate(async () => { await reader.view.goTo('epubcfi(/6/10)'); await t.settle(); return t.rect('Title') })
  assert.ok(width(title) < 160, `title width ${width(title)}`)

  // Off again: whole pages, same page.
  const off = await tab.evaluate(async layout => {
    await reader.view.goTo('epubcfi(/6/4)'); await t.settle()
    const ok = await window.setPdfReadingLayout(layout, true); await t.settle()
    return { ok, page: t.page(), rect: t.rect('MARK2') }
  }, layout(false))
  assert.deepEqual([off.ok, off.page], [true, 1])
  assert.ok(Math.abs(width(off.rect) - width(whole.rect)) < 1)
  await tab.close()

  // Opened with the switch on; two pages side by side, each with its own crop.
  const wide = await open(bytes, 'pdf', { answers: answer(true), initialCfi: 'epubcfi(/6/6)',
    style: { maxColumnCount: 2 }, viewport: { width: 1100, height: 700 } })
  await wide.evaluate(inPage)
  const pair = await wide.evaluate(async () => { await t.settle(); return { columns: reader.view.renderer.visibleColumns, three: t.rect('MARK3'), four: t.rect('MARK4') } })
  assert.equal(pair.columns, 2)
  const both = await ink(browser, wide, 'red')
  covers({ ...pair.three, right: pair.four.right }, both, 'two pages')
}).then(() => { if (!process.exitCode) console.log('pdf-trim: ok') })
