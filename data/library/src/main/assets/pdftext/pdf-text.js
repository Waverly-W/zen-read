// Host-only helpers for turning a PDF into a text book (docs/pdf-reflow.md), not part of upstream
// foliate-js. Evaluated in the reader page once `reader.view.book` is ready. Each helper sends its
// result through the bridge as `zenPdfTextResult({key, ...})`, because evaluateJavascript cannot
// await. Only facts are read here; what they mean is decided in Kotlin (PdfPageLines and on).
(function () {
  if (window.zenPdfTextMeta) return true
  const send = (key, data) => window.flutter_inappwebview.callHandler('zenPdfTextResult', Object.assign({ key }, data))
  const answer = (key, work) => work().then(data => send(key, data), e => send(key, { error: String((e && e.message) || e) }))
  const book = () => reader.view.book
  const round = n => Math.round(n * 100) / 100

  // Below this many characters a page is checked for a picture that covers much of it.
  const FEW_CHARACTERS = 200
  const PICTURE_COVERAGE = 0.25
  // A drawing made of lines instead of an image.
  const DRAWING_PATHS = 150
  // Share of the page that is not white: filled shapes, a colored background.
  const PICTURE_INK = 0.08

  // Characters a font without a Unicode table comes out as: private use, U+FFFD, controls.
  const unusable = c => (c >= 0xE000 && c <= 0xF8FF) || c === 0xFFFD || c < 0x20 || c >= 0xF0000
  const count = text => {
    let good = 0, bad = 0
    for (const ch of text) {
      if (/\s/.test(ch)) continue
      if (unusable(ch.codePointAt(0))) bad++; else good++
    }
    return [good, bad]
  }

  // Draws the page [width] pixels wide on white and gives the canvas to [use].
  const draw = async (page, width, use) => {
    const natural = page.getViewport({ scale: 1 })
    const viewport = page.getViewport({ scale: Math.min(width / natural.width, width * 1.5 / natural.height) })
    const canvas = document.createElement('canvas')
    try {
      canvas.width = Math.floor(viewport.width)
      canvas.height = Math.floor(viewport.height)
      const canvasContext = canvas.getContext('2d')
      const task = page.render({ canvasContext, viewport, intent: 'print', background: 'rgb(255,255,255)' })
      // pdf.js waits for animation frames, which a WebView that is never shown does not get.
      task.onContinue = resume => setTimeout(resume, 0)
      await task.promise
      return use(canvas)
    } finally {
      canvas.width = canvas.height = 0
    }
  }

  const ink = canvas => {
    const small = document.createElement('canvas')
    small.width = small.height = 160
    const context = small.getContext('2d')
    context.drawImage(canvas, 0, 0, 160, 160)
    const { data } = context.getImageData(0, 0, 160, 160)
    let darkest = 255, dark = 0
    for (let i = 0; i < data.length; i += 4) {
      const value = Math.min(data[i], data[i + 1], data[i + 2])
      darkest = Math.min(darkest, value)
      if (value < 225) dark++
    }
    small.width = small.height = 0
    return { darkest, share: dark / (160 * 160) }
  }

  window.zenPdfTextMeta = key => answer(key, async () => {
    const pdf = book().pdfDocument
    // WebView < 100 runs the old engine bundle, which does not expose the document.
    if (!pdf) return { unsupported: true }
    const outline = []
    const visit = (items, level) => {
      for (const item of items || []) {
        const label = (item.label || '').replace(/\s+/g, ' ').trim()
        if (label && item.startPage) outline.push({ label, level, page: item.startPage - 1 })
        visit(item.subitems, level + 1)
      }
    }
    if (book().toc !== book().indexToc) visit(book().toc, 1)
    return { pages: pdf.numPages, outline }
  })

  // How many readable characters a page has, to tell a scanned book early.
  window.zenPdfTextCount = (key, index) => answer(key, async () => {
    const page = await book().pdfDocument.getPage(index + 1)
    const { items } = await page.getTextContent()
    return { chars: count(items.map(item => item.str || '').join(''))[0] }
  })

  // The page's text runs: [x, baseline y from the top, width, font size, text], in points.
  window.zenPdfTextPage = (key, index) => answer(key, async () => {
    const page = await book().pdfDocument.getPage(index + 1)
    const { transform: v, width, height } = page.getViewport({ scale: 1 })
    const { items, styles } = await page.getTextContent()
    let runs = [], chars = 0, bad = 0, turned = 0
    for (const { str, transform: t, width: advance, fontName } of items) {
      if (!str) continue
      const [good, broken] = count(str)
      const a = v[0] * t[0] + v[2] * t[1], b = v[1] * t[0] + v[3] * t[1]
      const c = v[0] * t[2] + v[2] * t[3], d = v[1] * t[2] + v[3] * t[3]
      const size = Math.hypot(c, d)
      // Vertical writing and turned text (watermarks, sideways tables) have no lines to join.
      if ((styles[fontName] && styles[fontName].vertical) || Math.abs(b) > 0.03 * Math.hypot(a, b) || a < 0) {
        turned += good
        continue
      }
      chars += good
      bad += broken
      runs.push([round(v[0] * t[4] + v[2] * t[5] + v[4]), round(v[1] * t[4] + v[3] * t[5] + v[5]), round(advance), round(size), str])
    }
    if (turned > chars || bad > 0.3 * (chars + bad)) { runs = []; chars = 0 }
    let picture = false, blank = false
    if (chars < FEW_CHARACTERS) {
      const facts = await book().documentAnalysis.page(index)
      const { fnArray } = await page.getOperatorList()
      const paths = fnArray.reduce((n, op) => op === pdfjsLib.OPS.constructPath ? n + 1 : n, 0)
      blank = facts.kind === 'blank' && !turned
      picture = !blank && (chars === 0 || facts.imageCoverage > PICTURE_COVERAGE || paths > DRAWING_PATHS ||
        (paths > 0 && (await draw(page, 160, canvas => ink(canvas))).share > PICTURE_INK))
    }
    page.cleanup()
    return { width: round(width), height: round(height), chars, picture, blank, runs }
  })

  // The page drawn as a JPEG, or {blank: true} when nothing shows on it.
  window.zenPdfTextImage = (key, index) => answer(key, async () => {
    const page = await book().pdfDocument.getPage(index + 1)
    try {
      return await draw(page, 1400, canvas => ink(canvas).darkest > 235
        ? { blank: true } : { jpeg: canvas.toDataURL('image/jpeg', 0.82).split(',')[1] })
    } finally {
      page.cleanup()
    }
  })
  return true
})()
