// The page helpers of the text version of a PDF (docs/pdf-reflow.md) on a PDF printed by Chrome.
//   node data/library/src/test/js/pdf-text.mjs            checks what pdf-text.js reads
//   node data/library/src/test/js/pdf-text.mjs --write    also renews the pages PdfTextSampleTest uses
//   node data/library/src/test/js/pdf-text.mjs --read x.pdf out.jsonl    reads any PDF, to look at
// When PdfTextSampleTest has left its EPUB in build/, that is opened too: the CFI of every page has
// to show that page's text. Needs Chrome and Playwright (reader/engine/src/test/js/browser-reader.mjs).
import assert from 'node:assert/strict'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { root, withBrowser } from '../../../../../reader/engine/src/test/js/browser-reader.mjs'

const script = readFileSync(join(root, 'data/library/src/main/assets/pdftext/pdf-text.js'), 'utf8')
const sample = join(root, 'data/library/src/test/resources/pdftext/sample.jsonl')
const epub = join(root, 'data/library/build/pdftext/sample.epub')

const words = (name, n) => Array.from({ length: n }, (_, i) => `${name}${i} text`).join(' ')
const zh = '这一段中文用来检查换行：每一行写满以后接着写下一行，合起来的时候中间不能多出空格。'
const html = `<style>
  @page { size: 420pt 595pt; margin: 60pt 50pt }
  body { font: 11pt/1.5 serif; margin: 0; text-align: justify }
  p { margin: 0; text-indent: 2em } h1 { font-size: 20pt; break-before: page; margin: 0 0 1em } h2 { font-size: 15pt }
  .two { columns: 2; column-gap: 24pt } .picture { break-before: page; break-after: page; height: 400pt }
</style>
<h1 style="break-before: auto">Chapter One</h1><p>${words('alpha', 260)} end of alpha.</p><p>${words('beta', 200)} end of beta.</p>
<h2>Smaller heading</h2><p>${words('gamma', 60)} end of gamma.</p>
<div class="picture"><svg width="320" height="400" viewBox="0 0 320 400"><rect width="320" height="400" fill="#246"/><circle cx="160" cy="200" r="90" fill="#fc3"/></svg></div>
<h1>第二章 中文</h1>${`<p>${zh.repeat(5)}</p>`.repeat(4)}
<h1>Chapter Three</h1><div class="two"><p>${words('left', 150)}</p><p>${words('right', 150)} end of columns.</p></div>`

const read = async tab => {
  await tab.evaluate(script)
  const call = async (name, ...args) => {
    const key = `${name}${args}`
    await tab.evaluate(`${name}(${JSON.stringify(key)}${args.map(arg => `, ${arg}`).join('')})`)
    const { value } = await (await tab.waitForFunction(key => window.events.find(e => e.name === 'zenPdfTextResult' && e.value.key === key), key)).jsonValue()
    assert.equal(value.error, undefined, value.error)
    delete value.key
    return value
  }
  const meta = await call('zenPdfTextMeta')
  const pages = []
  for (let i = 0; i < meta.pages; i++) pages.push(await call('zenPdfTextPage', i))
  return { call, meta, pages }
}
const save = (file, { meta, pages }) => writeFileSync(file, [meta, ...pages].map(line => JSON.stringify(line)).join('\n') + '\n')

const [mode, source, target] = process.argv.slice(2)
await withBrowser('pdf-text', async ({ pdf, open }) => {
  if (mode === '--read') return save(target, await read(await open(readFileSync(source), 'pdf')))

  const bytes = await pdf(html, {
    outline: true, tagged: true, displayHeaderFooter: true,
    headerTemplate: '<div style="font-size:8pt;width:100%;text-align:center">The Running Header</div>',
    footerTemplate: '<div style="font-size:8pt;width:100%;text-align:center"><span class="pageNumber"></span></div>',
  })
  const tab = await open(bytes, 'pdf')
  const result = await read(tab)
  const { call, meta, pages } = result
  assert.deepEqual(meta.outline.map(({ label, level }) => [label, level]),
    [['Chapter One', 1], ['Smaller heading', 2], ['第二章 中文', 1], ['Chapter Three', 1]])
  const picture = pages.findIndex(page => page.picture)
  assert.equal(pages.filter(page => page.picture).length, 1)
  const { jpeg } = await call('zenPdfTextImage', picture)
  assert.equal(Buffer.from(jpeg, 'base64').subarray(0, 2).toString('hex'), 'ffd8')
  assert.ok((await call('zenPdfTextCount', 0)).chars > 500)
  // Baselines count from the top, inside the page.
  const [x, y, width, size] = pages[0].runs.find(run => run[4].startsWith('Chapter'))
  assert.ok(x > 45 && y > 60 && y < 100 && width > 80 && Math.abs(size - 20) < .5, `${[x, y, width, size]}`)
  await tab.close()

  const blank = await open(await pdf('<style>@page { size: 420pt 595pt }</style><p>One</p><div style="break-before: page; break-after: page; height: 9pt"></div><p>Three</p>'), 'pdf')
  assert.deepEqual((await read(blank)).pages.map(page => [page.blank, page.picture]), [[false, false], [true, false], [false, false]])
  await blank.close()

  if (mode === '--write') save(sample, result)
  if (existsSync(epub)) {
    const places = JSON.parse(readFileSync(`${epub}.json`, 'utf8'))
    for (const { cfi, starts } of places) {
      const book = await open(readFileSync(epub), 'epub', { initialCfi: cfi })
      const shown = await book.evaluate(() => {
        const range = reader.view.lastLocation?.range
        return range ? range.toString().replace(/\s+/g, ' ').trim() : ''
      })
      // The page of the reader that holds the place; the text begins somewhere on it.
      assert.ok(shown.includes(starts), `${cfi}: "${starts}" is not in "${shown.slice(0, 200)}"`)
      await book.close()
    }
    console.log(`pdf-text: ${places.length} places opened`)
  }
  console.log('pdf-text: ok')
})
