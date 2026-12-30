// Shared by the PDF tests: serves the reader assets, prints HTML to PDF with Chrome, and opens a
// book in the whole reader the way the Android host does. Needs Chrome and the Playwright that
// web/ installs (`npm ci` in web/), or ZENREAD_NODE_MODULES=<dir with playwright>.
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { readFileSync } from 'node:fs'
import { extname, join, normalize } from 'node:path'
import { fileURLToPath } from 'node:url'

export const root = fileURLToPath(new URL('../../../../..', import.meta.url))
const assets = join(root, 'reader/engine/src/main/assets/reader')
const types = { '.js': 'text/javascript', '.mjs': 'text/javascript', '.html': 'text/html', '.txt': 'text/plain', '.css': 'text/css' }

const STYLE = {
  fontSize: 1.2, spacing: 1.6, paragraphSpacing: 1, textIndent: 2, sideMargin: 6, pageTurnStyle: 'none', fontColor: '#000000',
  backgroundColor: '#ffffff', topMargin: 40, bottomMargin: 40, fontName: 'system', fontPath: '', fontWeight: 400, chineseConversion: 'off',
  maxColumnCount: 1, columnThreshold: 720, letterSpacing: 0, headingFontSize: 1, justify: true, textAlign: 'auto', writingMode: 'auto',
  useBookStyles: false, mobileTouchPaging: true, mobileImageFit: true, scrollPagePercent: 80, scrollAutoAlign: true, continuousScroll: true,
  eInkDisableAnimations: true, backgroundImage: 'none', bgimgOpacity: 1, bgimgFit: 'cover', customTextFilters: [], customCSS: '',
  customHighlightRules: [], customCSSEnabled: false, codeHighlightTheme: 'default',
}

/** Runs [test]; prints SKIPPED and returns when Playwright is not installed. */
export async function withBrowser(name, test, timeoutMs = 180_000) {
  let chromium
  try {
    const modules = process.env.ZENREAD_NODE_MODULES ?? join(root, 'web/node_modules')
    ;({ chromium } = createRequire(join(modules, 'x.js'))('playwright'))
  } catch {
    console.log(`SKIPPED ${name}: Playwright is not installed (npm ci in web/)`)
    return
  }
  const books = new Map()
  const server = createServer((request, response) => {
    const path = decodeURIComponent(new URL(request.url, 'http://x').pathname)
    if (books.has(path)) return response.end(books.get(path))
    try {
      const file = readFileSync(join(assets, normalize(path).replace(/^\/reader\//, '/')))
      response.setHeader('content-type', types[extname(path)] ?? 'application/octet-stream')
      response.end(file)
    } catch { response.statusCode = 404; response.end() }
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const origin = `http://127.0.0.1:${server.address().port}`
  const browser = await chromium.launch({ channel: process.env.ZENREAD_CHROME ?? 'chrome' })
  const watchdog = setTimeout(() => { console.error(`${name}: timed out`); process.exit(1) }, timeoutMs)
  try {
    await test({
      browser,
      /** [html] printed as a PDF; the page size and margins come from its `@page` rule. */
      async pdf(html, options = {}) {
        const page = await browser.newPage()
        await page.setContent(html)
        const bytes = await page.pdf({ preferCSSPageSize: true, printBackground: true, ...options })
        await page.close()
        return bytes
      },
      /** Opens [bytes] as `book.<extension>`; [answers] are the host's replies by handler name. */
      async open(bytes, extension, { style = {}, initialCfi = '', answers = {}, viewport = { width: 400, height: 700 } } = {}) {
        const path = `/book${books.size}.${extension}`
        books.set(path, bytes)
        const page = await browser.newPage({ viewport })
        page.on('pageerror', error => { console.error('page error', error); process.exitCode = 1 })
        await page.addInitScript(answers => {
          window.events = []
          window.flutter_inappwebview = { callHandler: async (name, value) => {
            window.events.push({ name, value: JSON.parse(JSON.stringify(value ?? null)) })
            return answers[name] ?? null
          } }
        }, answers)
        const query = { importing: false, url: path, initialCfi, style: { ...STYLE, ...style },
          readingRules: { convertChineseMode: 'none', bionicReadingMode: false } }
        await page.goto(`${origin}/reader/index.html?${Object.entries(query).map(([k, v]) => `${k}=${encodeURIComponent(JSON.stringify(v))}`).join('&')}`)
        await page.waitForFunction(() => window.events.some(({ name }) => name === 'onLoadEnd') &&
          window.events.some(({ name }) => name === 'onRelocated'))
        return page
      },
    })
  } finally {
    clearTimeout(watchdog)
    await browser.close()
    server.close()
  }
}
