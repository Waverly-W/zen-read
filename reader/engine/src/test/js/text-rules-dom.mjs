// Text rules (text-filter.js) in a real browser: positions do not move, and the page, read-aloud
// and the selection show what docs/text-rules.md says. Needs Chrome and the Playwright that web/
// installs (`npm ci` in web/). Run from the repository root:
//   node reader/engine/src/test/js/text-rules-dom.mjs
// Elsewhere: ZENREAD_NODE_MODULES=<dir with playwright>.
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { readFileSync } from 'node:fs'
import { extname, join, normalize } from 'node:path'
import { fileURLToPath } from 'node:url'
import { crc32 } from 'node:zlib'

const root = fileURLToPath(new URL('../../../../..', import.meta.url))
const assets = join(root, 'reader/engine/src/main/assets/reader')
let chromium
try {
  const modules = process.env.ZENREAD_NODE_MODULES ?? join(root, 'web/node_modules')
  ;({ chromium } = createRequire(join(modules, 'x.js'))('playwright'))
} catch {
  console.log('SKIPPED text-rules-dom: Playwright is not installed (npm ci in web/)')
  process.exit(0)
}

/** A zip with stored entries; enough for a test book. */
const zip = files => {
  const parts = [], central = []
  let offset = 0
  for (const [name, text] of files) {
    const data = Buffer.from(text), path = Buffer.from(name), head = Buffer.alloc(26)
    head.writeUInt16LE(20, 0)
    head.writeUInt32LE(crc32(data), 10)
    head.writeUInt32LE(data.length, 14)
    head.writeUInt32LE(data.length, 18)
    head.writeUInt16LE(path.length, 22)
    parts.push(Buffer.from('PK\x03\x04'), head, path, data)
    const tail = Buffer.alloc(16)
    tail.writeUInt32LE(offset, 12)
    central.push(Buffer.from('PK\x01\x02\x14\x00'), head, tail.subarray(0, 0), Buffer.alloc(6), Buffer.alloc(4), tail.subarray(12), path)
    offset += 30 + path.length + data.length
  }
  const directory = Buffer.concat(central), end = Buffer.alloc(18)
  end.writeUInt16LE(files.length, 4)
  end.writeUInt16LE(files.length, 6)
  end.writeUInt32LE(directory.length, 8)
  end.writeUInt32LE(offset, 12)
  return Buffer.concat([...parts, directory, Buffer.from('PK\x05\x06'), end])
}

const xhtml = body => `<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>t</title></head><body>${body}</body></html>`
const paragraphs = (from, to) => Array.from({ length: to - from }, (_, i) =>
  `<p id="p${from + i}">第${from + i}段。张三丰走在<b>山路</b>上，看见一只白鹤飞过，便停下脚步。他想起往事，叹了一口气，又继续向前走去，直到天色渐暗。【本书首发某站】远处传来钟声。</p>`).join('\n')
const chapters = [
  xhtml(`<h1>第一章</h1>\n${paragraphs(0, 40)}\n<p id="ad">请收藏本站，最快更新！</p>\n${paragraphs(40, 60)}`),
  xhtml(`<h1>第二章</h1><p id="only">张三丰。</p><p id="ad2">请收藏本站，最快更新！</p>${paragraphs(100, 130)}`),
]
const book = zip([
  ['mimetype', 'application/epub+zip'],
  ['META-INF/container.xml', '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'],
  ['book.opf', `<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">x</dc:identifier><dc:title>t</dc:title><dc:language>zh</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>${chapters.map((_, i) => `<item id="c${i}" href="c${i}.xhtml" media-type="application/xhtml+xml"/>`).join('')}</manifest><spine>${chapters.map((_, i) => `<itemref idref="c${i}"/>`).join('')}</spine></package>`],
  ['nav.xhtml', xhtml(`<nav epub:type="toc"><ol>${chapters.map((_, i) => `<li><a href="c${i}.xhtml">c${i}</a></li>`).join('')}</ol></nav>`)],
  ...chapters.map((text, i) => [`c${i}.xhtml`, text]),
])

const types = { '.js': 'text/javascript', '.mjs': 'text/javascript', '.html': 'text/html', '.txt': 'text/plain', '.css': 'text/css' }
const server = createServer((request, response) => {
  const path = decodeURIComponent(new URL(request.url, 'http://x').pathname)
  if (path === '/book.epub') return response.end(book)
  if (path === '/blank') return response.setHeader('content-type', 'text/html').end('<!DOCTYPE html><title>blank</title>')
  try {
    const file = readFileSync(join(assets, normalize(path).replace(/^\/reader\//, '/')))
    response.setHeader('content-type', types[extname(path)] ?? 'application/octet-stream')
    response.end(file)
  } catch { response.statusCode = 404; response.end() }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const origin = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: process.env.ZENREAD_CHROME ?? 'chrome' })
const watchdog = setTimeout(() => { console.error('text-rules-dom: timed out'); process.exit(1) }, 180_000)

const RULES = [
  { id: 'ad', pattern: '【本书首发某站】' },
  { id: 'name', pattern: '张三丰', replacement: '张君宝大侠' },
  { id: 'block', pattern: '最快更新', filterMode: 'paragraph' },
  { id: 'regex', pattern: '第(\\d+)段', regex: true, replacement: '¶$1' },
  { id: 'across', pattern: '在山路上', replacement: '于道中' },
]

try {
  // 1. Every position of a document resolves to the same character with and without rules.
  {
    const page = await browser.newPage()
    await page.goto(`${origin}/blank`)
    const checked = await page.evaluate(async rules => {
      const { applyTextFilters, resolveTextRules, prepareTextFilters, originalTexts } = await import('/reader/src/text-filter.js')
      const { preparePageRuns } = await import('/reader/src/text-page-layout.js')
      const CFI = await import('/reader/src/epubcfi.js')
      const bodies = [
        '<p>张三丰走在<b>山路</b>上。【本书首发某站】完</p>\n<p>请收藏，最快更新！</p>\n<p>【本书首发某站】</p><p>第1段第2段</p>',
        'x张三丰<br/>最快更新<br/>张三丰<i>张三丰</i>y<br/><img src="data:,"/>最快更新',
        '<div>前文<p>张三<em>丰</em>张三丰</p>后文张三丰</div><div id="a"><!-- c -->张三丰<!-- c -->张三丰</div>',
        '<p><ruby>张<rt>zhāng</rt></ruby>三丰和<ruby>张三丰<rt>zsf</rt></ruby></p><p>  \n 张三丰\n  </p><table><tr><td>最快更新</td><td>张三丰</td></tr></table>',
        '<h1>张三丰</h1><ul><li>最快更新</li><li>第3段<a href="#n">1</a>张三丰</li></ul><p><span><span>张三丰</span></span></p>',
      ]
      const load = async body => {
        const frame = document.createElement('iframe')
        frame.srcdoc = `<!DOCTYPE html><html><head><title>t</title></head><body>${body}</body></html>`
        document.body.append(frame)
        await new Promise(resolve => frame.onload = resolve)
        return frame.contentDocument
      }
      const nodesOf = doc => {
        const walker = doc.createTreeWalker(doc.body, 4), nodes = []
        for (let n = walker.nextNode(); n; n = walker.nextNode()) nodes.push(n)
        return nodes
      }
      const offsets = doc => {
        const map = new Map()
        let at = 0
        for (const node of nodesOf(doc)) { map.set(node, at); at += node.length }
        return map
      }
      const cfiAt = (doc, node, offset) => {
        const range = doc.createRange()
        range.setStart(node, offset)
        return CFI.fromRange(range)
      }
      // The character a CFI points at. CFI.toRange works on the parts after the spine step.
      const resolve = (doc, map, cfi) => {
        const range = CFI.toRange(doc, CFI.parse(cfi)), { startContainer: node, startOffset } = range
        if (!map.has(node)) throw new Error(`${cfi} is not in the text: ${node.nodeName}`)
        return map.get(node) + startOffset
      }
      let checked = 0
      const fail = (...parts) => { throw new Error(parts.join(' | ')) }
      for (const body of bodies) for (const set of [rules, rules.slice(0, 2), rules.slice(2, 3), rules.slice(3)]) for (const runs of ['none', 'before', 'after', 'both']) {
        const plain = await load(body), ruled = await load(body)
        const texts = originalTexts(plain)
        if (runs === 'before' || runs === 'both') preparePageRuns(ruled)
        const resolved = resolveTextRules(set, s => s)
        await prepareTextFilters(ruled, resolved)
        applyTextFilters(ruled, resolved)
        if (runs === 'after' || runs === 'both') preparePageRuns(ruled)
        if (plain.body.textContent !== ruled.body.textContent) fail('text changed', body)
        const plainMap = offsets(plain), ruledMap = offsets(ruled)
        // Rules off -> on, and back to the same string.
        for (const node of nodesOf(plain)) for (let i = 0; i <= node.length; i++) {
          const cfi = cfiAt(plain, node, i), at = resolve(ruled, ruledMap, cfi)
          if (at !== resolve(plain, plainMap, cfi)) fail('off to on', body, runs, cfi, at)
          const back = CFI.toRange(ruled, CFI.parse(cfi))
          if (CFI.fromRange(back) !== cfi) fail('round trip', body, runs, cfi, CFI.fromRange(back))
          checked++
        }
        // Rules on -> off, also from the runs' own elements.
        for (const node of nodesOf(ruled)) for (let i = 0; i <= node.length; i++) {
          const cfi = cfiAt(ruled, node, i)
          const at = resolve(plain, plainMap, cfi)
          if (at !== ruledMap.get(node) + i) fail('on to off', body, runs, cfi, at, ruledMap.get(node) + i)
          checked++
        }
        for (const el of ruled.body.querySelectorAll('[data-modu-text-filter]')) for (const end of [false, true]) {
          const first = nodesOf(ruled).filter(node => el.contains(node))
          const cfi = cfiAt(ruled, el, end ? el.childNodes.length : 0)
          const node = end ? first.at(-1) : first[0]
          const at = resolve(plain, plainMap, cfi)
          if (at !== ruledMap.get(node) + (end ? node.length : 0)) fail('run element', body, runs, cfi, at)
          checked++
        }
        // Taking the rules off gives the original nodes back.
        applyTextFilters(ruled, [])
        if (ruled.body.querySelector('[data-modu-text-filter]')) fail('runs left', body)
        if (runs === 'none' && ruled.body.innerHTML.replaceAll(' style=""', '') !== plain.body.innerHTML) fail('not restored', body, ruled.body.innerHTML)
        if (runs === 'none' && JSON.stringify(originalTexts(ruled)) !== JSON.stringify(texts)) fail('nodes', body)
        for (const frame of document.querySelectorAll('iframe')) frame.remove()
      }
      return checked
    }, RULES)
    console.log(`positions: ${checked} checked`)
    await page.close()
  }

  // 2. A regular expression that never ends is stopped, without holding the page.
  {
    const page = await browser.newPage()
    await page.goto(`${origin}/blank`)
    const slow = await page.evaluate(async () => {
      const { applyTextFilters, configureTextFilters, prepareTextFilters } = await import('/reader/src/text-filter.js')
      const statuses = []
      configureTextFilters({
        rules: () => [{ id: 'slow', pattern: '(a+)+$', regex: true }, { id: 'ok', pattern: 'b+', regex: true, replacement: 'B' },
          { id: 'bad', pattern: '(', regex: true }],
        onStatus: status => statuses.push(status),
      })
      document.body.innerHTML = `<p id="x">${'a'.repeat(40)}bb</p>`
      let ticks = 0
      const timer = setInterval(() => ticks++, 10)
      const started = performance.now()
      await prepareTextFilters(document)
      clearInterval(timer)
      applyTextFilters(document)
      const first = performance.now() - started
      document.body.innerHTML = `<p id="x">${'a'.repeat(41)}bb</p>`
      const again = performance.now()
      await prepareTextFilters(document)
      return { statuses, ticks, first, second: performance.now() - again,
        markers: document.querySelectorAll('[data-modu-text]').length }
    })
    assert.deepEqual(slow.statuses.slice(0, 2), [{ status: 'timeout', id: 'slow' }, { status: 'invalid', id: 'bad' }])
    assert.ok(slow.ticks > 10, `page blocked (${slow.ticks} ticks)`)
    assert.ok(slow.first < 3000 && slow.second < 300, JSON.stringify(slow))
    console.log(`slow rule: stopped after ${Math.round(slow.first)} ms, then skipped (${Math.round(slow.second)} ms)`)
    await page.close()
  }

  // 3. The whole reader, as the Android host opens it.
  const style = {
    fontSize: 1.2, spacing: 1.6, paragraphSpacing: 1, textIndent: 2, sideMargin: 6, pageTurnStyle: 'slide', fontColor: '#000000',
    backgroundColor: '#ffffff', topMargin: 40, bottomMargin: 40, fontName: 'system', fontPath: '', fontWeight: 400, chineseConversion: 'off',
    maxColumnCount: 1, columnThreshold: 720, letterSpacing: 0, headingFontSize: 1, justify: true, textAlign: 'auto', writingMode: 'auto',
    useBookStyles: false, mobileTouchPaging: true, mobileImageFit: true, scrollPagePercent: 80, scrollAutoAlign: true, continuousScroll: true,
    eInkDisableAnimations: true, backgroundImage: 'none', bgimgOpacity: 1, bgimgFit: 'cover', customTextFilters: [], customCSS: '',
    customHighlightRules: [], customCSSEnabled: false, codeHighlightTheme: 'default',
  }
  const open = async (overrides, initialCfi = '') => {
    const page = await browser.newPage({ viewport: { width: 400, height: 700 } })
    page.on('pageerror', error => { console.error('page error', error); process.exitCode = 1 })
    await page.addInitScript(() => {
      window.events = []
      window.flutter_inappwebview = { callHandler: async (name, value) => { window.events.push({ name, value: JSON.parse(JSON.stringify(value ?? null)) }); return null } }
    })
    const query = { importing: false, url: '/book.epub', initialCfi, style: { ...style, ...overrides },
      readingRules: { convertChineseMode: 'none', bionicReadingMode: false } }
    await page.goto(`${origin}/reader/index.html?${Object.entries(query).map(([k, v]) => `${k}=${encodeURIComponent(JSON.stringify(v))}`).join('&')}`)
    await page.waitForFunction(() => window.events.some(({ name }) => name === 'onLoadEnd') &&
      window.events.some(({ name }) => name === 'onRelocated'))
    return page
  }
  const helpers = () => {
    const doc = () => reader.view.renderer.getContents()[0].doc
    window.t = {
      doc,
      /** Characters on the page that are visible in the frame, as painted: text plus replacements. */
      shown: el => {
        let out = ''
        const walker = doc().createTreeWalker(el ?? doc().body, 1 | 4)
        for (let n = walker.nextNode(); n; n = walker.nextNode()) {
          if (n.nodeType === 1) { if (n.matches('[data-modu-text]') && n.getClientRects().length) out += n.dataset.moduText; continue }
          const range = doc().createRange()
          range.selectNodeContents(n)
          if ([...range.getClientRects()].some(r => r.width > 0)) out += n.data
        }
        return out
      },
      /** The first element on the current page. */
      onPage: id => {
        const el = doc().getElementById(id), frame = doc().defaultView.frameElement.getBoundingClientRect()
        const marked = el.getClientRects().length ? el : null
        return !!marked && [...marked.getClientRects()].some(r => r.left + frame.left < innerWidth && r.right + frame.left > 0 &&
          r.top + frame.top < innerHeight && r.bottom + frame.top > 0)
      },
      cfiOf: (id, start, end) => {
        const nodes = [], walker = doc().createTreeWalker(doc().getElementById(id), 4)
        for (let n = walker.nextNode(); n; n = walker.nextNode()) nodes.push(n)
        const at = offset => { for (const n of nodes) { if (offset <= n.length && n.length) return [n, offset]; offset -= n.length } }
        const range = doc().createRange()
        range.setStart(...at(start)); range.setEnd(...at(end))
        return reader.view.getCFI(reader.view.renderer.getContents()[0].index, range)
      },
      text: cfi => { const r = reader.view.resolveNavigation(cfi); return r.anchor(doc()).toString() },
      settle: () => new Promise(resolve => setTimeout(resolve, 400)),
    }
  }

  for (const pageTurnStyle of ['slide', 'scroll']) {
    const plain = await open({ pageTurnStyle })
    await plain.evaluate(helpers)
    const marks = await plain.evaluate(async () => {
      const marks = {
        whole: t.cfiOf('p3', 4, 7), part: t.cfiOf('p3', 5, 9), hidden: t.cfiOf('p20', 62, 66), ad: t.cfiOf('ad', 2, 5), across: t.cfiOf('p30', 6, 20),
      }
      const texts = Object.fromEntries(Object.entries(marks).map(([k, cfi]) => [k, t.text(cfi)]))
      return { marks, texts }
    })
    assert.equal(marks.texts.whole, '张三丰')

    const ruled = await open({ pageTurnStyle, customTextFilters: RULES })
    await ruled.evaluate(helpers)
    const seen = await ruled.evaluate(async marks => {
      const p3 = t.shown(t.doc().getElementById('p3')), ad = t.shown(t.doc().getElementById('ad'))
      const cfis = { whole: t.cfiOf('p3', 4, 7), part: t.cfiOf('p3', 5, 9), hidden: t.cfiOf('p20', 62, 66), ad: t.cfiOf('ad', 2, 5), across: t.cfiOf('p30', 6, 20) }
      const texts = Object.fromEntries(Object.entries(marks).map(([k, cfi]) => [k, t.text(cfi)]))
      // Positions inside hidden text still open at that place.
      const lands = {}
      for (const [key, id] of [['hidden', 'p20'], ['ad', 'p40'], ['across', 'p30']]) {
        await reader.view.goTo(marks[key]); await t.settle()
        lands[key] = t.onPage(id)
      }
      return { p3, ad, cfis, texts, lands }
    }, marks.marks)
    assert.equal(seen.p3, '¶3。张君宝大侠走于道中，看见一只白鹤飞过，便停下脚步。他想起往事，叹了一口气，又继续向前走去，直到天色渐暗。远处传来钟声。')
    assert.equal(seen.ad, '')
    assert.deepEqual(seen.cfis, marks.marks, 'CFIs made with rules on')
    assert.deepEqual(seen.texts, marks.texts, 'CFIs resolved with rules on')
    assert.deepEqual(seen.lands, { hidden: true, ad: true, across: true })

    // Highlights cover the new words, and stay on their text when the rules change.
    const drawn = await ruled.evaluate(async ({ marks, rules }) => {
      await reader.view.goTo(marks.whole); await t.settle()
      await reader.addAnnotation({ id: 1, value: marks.whole, type: 'highlight', color: 'ffcc00', note: '' })
      const boxes = () => {
        const [content] = reader.view.renderer.getContents()
        return [...content.overlayer.element.querySelectorAll('rect,path')].map(r => r.getBoundingClientRect()).map(r => Math.round(r.width)).filter(w => w > 0)
      }
      const wordWidth = Math.round([...t.doc().getElementById('p3').querySelectorAll('[data-modu-text]')]
        .find(el => el.dataset.moduText === '张君宝大侠').getBoundingClientRect().width)
      const on = boxes(), since = window.events.length
      window.changeStyle({ customTextFilters: [] }); await t.settle(); await t.settle()
      const off = boxes(), offShown = t.shown(t.doc().getElementById('p3')), offPlace = t.onPage('p3')
      window.changeStyle({ customTextFilters: rules }); await t.settle(); await t.settle()
      return { on, off, wordWidth, offShown, offPlace, again: boxes(), place: t.onPage('p3'), actions: window.events.slice(since).filter(e => e.name === 'onRelocated' && e.value.readingAction).length }
    }, { marks: marks.marks, rules: RULES })
    assert.ok(drawn.on.length && Math.abs(drawn.on.reduce((a, b) => a + b) - drawn.wordWidth) <= 3, JSON.stringify(drawn))
    assert.ok(drawn.off.length && drawn.off[0] < drawn.on[0], JSON.stringify(drawn))
    assert.deepEqual(drawn.again, drawn.on)
    assert.ok(drawn.offPlace && drawn.place)
    assert.ok(drawn.offShown.includes('张三丰') && drawn.offShown.includes('首发'))
    assert.equal(drawn.actions, 0, 'a rule change is not a page turn')

    // Read aloud speaks what the page shows, at the CFIs of the original.
    const speak = page => page.evaluate(async () => {
      const units = []
      window.ttsSetParagraphMode(false)
      await reader.view.goTo(1); await t.settle()
      let text = await window.ttsHere()
      for (let i = 0; i < 6 && text; i++) {
        const { cfi } = window.ttsCurrentDetail()
        units.push([text.trim(), t.text(cfi).trim(), cfi])
        text = await window.ttsNext()
      }
      window.ttsStop()
      return units
    })
    const spoken = await speak(ruled), spokenPlain = await speak(plain)
    assert.deepEqual(spoken.slice(0, 4).map(([text]) => text), ['第二章', '张君宝大侠。', '¶100。', '张君宝大侠走于道中，看见一只白鹤飞过，便停下脚步。'])
    assert.equal(spoken[1][1], '张三丰。')
    assert.equal(spoken[1][2], spokenPlain[1][2], 'same speech CFI')
    assert.ok(spoken.every(([text]) => !text.includes('首发') && !text.includes('收藏')))

    // Paragraph units (online voices) and following the voice through a replacement.
    const units = await ruled.evaluate(async () => {
      window.ttsSetParagraphMode(true, 100)
      await reader.view.goTo(1); await t.settle()
      await window.ttsHere()
      const list = window.ttsCollectDetails(4, true, 1).map(({ text }) => text)
      await window.ttsNext(); await window.ttsNext()
      const detail = window.ttsCurrentDetail()
      const at = text => { const r = reader.view.tts.progressRange({ offset: detail.text.indexOf(text) }); return r.startContainer.data.slice(r.startOffset, r.startOffset + 2) || r.startContainer.__moduText }
      const follow = [at('张君宝'), at('白鹤')]
      // Rules off while listening: the cursor stays and the text is the book's again.
      window.changeStyle({ customTextFilters: [] }); await t.settle(); await t.settle()
      const after = window.ttsCurrentDetail()
      window.ttsStop()
      return { list, follow, after: after.text, same: after.cfi === detail.cfi }
    })
    assert.ok(units.list[2].startsWith('¶100。张君宝大侠走于道中，看见'), JSON.stringify(units.list))
    assert.equal(units.follow[0], '张君宝大侠')
    assert.match(units.follow[1], /^白/)
    assert.ok(units.after.startsWith('第100段。张三丰走在山路上'), units.after)

    // The selection menu gets the book's text, which is what a rule or a highlight refers to.
    const selected = await open({ pageTurnStyle, customTextFilters: RULES })
    await selected.evaluate(helpers)
    const selection = await selected.evaluate(async () => {
      const { originalRangeText } = await import('/reader/src/text-filter.js')
      const { displayedText } = await import('/reader/src/text-filter.js')
      const p = t.doc().getElementById('p1')
      const all = t.doc().createRange()
      all.selectNodeContents(p)
      const clean = t.doc().createRange()
      const node = [...p.childNodes].flatMap(n => [...n.childNodes]).find(n => n.nodeType === 3 && n.data.includes('。')) ??
        p.querySelector('modu-page-run').firstChild
      clean.selectNodeContents(node)
      return { all: originalRangeText(all), clean: originalRangeText(clean), displayed: displayedText(p).trim(), source: p.textContent }
    })
    assert.equal(selection.all, selection.source.trim())
    assert.equal(selection.clean, null)
    assert.ok(selection.displayed.startsWith('¶1。张君宝大侠走于道中，') && !selection.displayed.includes('首发'))
    const hits = await selected.evaluate(async () => {
      const hits = []
      for await (const result of reader.view.search({ query: '张三丰走', index: 0 })) if (result.cfi) hits.push(result.cfi)
      return { count: hits.length, text: t.text(hits[3]) }
    })
    assert.deepEqual(hits, { count: 60, text: '张三丰走' }, 'search looks at the original text')
    for (const page of [plain, ruled, selected]) await page.close()
    console.log(`reader (${pageTurnStyle}): ok`)
  }

  // Turning into a preloaded chapter keeps its layout, and lines of cut paragraphs stay aligned.
  {
    const page = await open({ customTextFilters: RULES })
    await page.evaluate(helpers)
    const turned = await page.evaluate(async () => {
      const lines = () => {
        // Text of one page line must share its baseline, whether or not a rule cut it.
        const frame = t.doc().defaultView.frameElement.getBoundingClientRect(), tops = []
        for (const el of t.doc().querySelectorAll('modu-page-run:not(:has([data-modu-text-filter])),[data-modu-text]')) for (const r of el.getClientRects())
          if (r.width && r.left + frame.left >= 0 && r.right + frame.left <= innerWidth) tops.push(r.top)
        tops.sort((a, b) => a - b)
        const rows = [tops[0]]
        for (const top of tops) if (top - rows.at(-1) > 1) rows.push(top)
        return rows.slice(1).map((top, i) => top - rows[i])
      }
      const first = lines()
      window.changeStyle({ customTextFilters: [] }); await t.settle(); await t.settle()
      const off = lines()
      window.changeStyle({ customTextFilters: JSON.parse(new URLSearchParams(location.search).get('style')).customTextFilters })
      await t.settle(); await t.settle()
      const again = lines()
      for (let i = 0; i < 60 && reader.view.lastLocation.section.current === 0; i++) { await reader.view.next(); await new Promise(r => setTimeout(r, 350)) }
      return { first, off, again, section: reader.view.lastLocation.section.current, text: t.shown(t.doc().getElementById('only')), ad: t.shown(t.doc().getElementById('ad2')) }
    })
    assert.equal(turned.section, 1)
    assert.equal(turned.text, '张君宝大侠。')
    assert.equal(turned.ad, '')
    for (const rows of [turned.first, turned.off, turned.again])
      assert.ok(rows.length > 5 && Math.min(...rows) > 15, `uneven lines: ${rows.map(Math.round)}`)
    await page.close()
    console.log('chapter turn and line alignment: ok')
  }

  // Chinese conversion: a rule written in one script matches the converted page.
  {
    const page = await open({ customTextFilters: [{ id: 'a', pattern: '钟声', replacement: '笑声' }], chineseConversion: 's2t' })
    await page.evaluate(helpers)
    const text = await page.evaluate(async () => {
      const on = t.shown(t.doc().getElementById('p1'))
      window.changeStyle({ chineseConversion: 'off' }); await t.settle(); await t.settle()
      return [on.slice(-7), t.shown(t.doc().getElementById('p1')).slice(-7)]
    })
    assert.deepEqual(text, ['遠處傳來笑聲。', '远处传来笑声。'])
    await page.close()
    console.log('chinese conversion: ok')
  }
} finally {
  clearTimeout(watchdog)
  await browser.close()
  server.close()
}
if (!process.exitCode) console.log('text rules in Chrome: ok')
