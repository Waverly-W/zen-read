// Host-only helpers for exporting a book (docs/book-export.md), not part of upstream foliate-js.
// Evaluated in the reader page once `reader.view.book` is ready. Each helper sends its result
// through the bridge as `zenExportResult({key, ...})`, because evaluateJavascript cannot await.
(function () {
  if (window.zenExportMeta) return true
  const send = (key, data) => window.flutter_inappwebview.callHandler('zenExportResult', Object.assign({ key }, data))
  const norm = s => (s || '').replace(/\s+/g, ' ').trim()
  const book = () => reader.view.book
  const fileOf = i => String(i + 1).padStart(5, '0') + '.xhtml'
  const XHTML = 'http://www.w3.org/1999/xhtml'

  // ---- parsing sections ------------------------------------------------------------------

  const parse = (text, type) => {
    const html = /html/.test(type) && !/xhtml|xml/.test(type)
    let doc = new DOMParser().parseFromString(text, html ? 'text/html' : 'application/xhtml+xml')
    if (!html && doc.querySelector('parsererror')) doc = new DOMParser().parseFromString(text, 'text/html')
    return doc
  }

  // The section as the reader shows it: resources (images, styles, fonts) are blob: URLs.
  const loadDoc = async index => {
    const section = book().sections[index]
    if (!section || !section.load) return null
    const url = await section.load()
    if (typeof url !== 'string') return section.createDocument ? section.createDocument() : null
    const res = await fetch(url)
    const blob = await res.blob()
    return parse(await blob.text(), blob.type || res.headers.get('content-type') || '')
  }

  // A few parsed sections, for resolving links into them.
  const cache = new Map()
  const cachedDoc = async index => {
    if (cache.has(index)) return cache.get(index)
    const doc = loadDoc(index).catch(() => null)
    cache.set(index, doc)
    if (cache.size > 4) cache.delete(cache.keys().next().value)
    return doc
  }

  // ---- links and anchors -----------------------------------------------------------------

  // KF8 points into documents by `aid`; it becomes an id so links can name it.
  const anchorId = el => el ? (el.id || (el.getAttribute('aid') ? 'aid-' + el.getAttribute('aid') : null)) : null

  // Ids to give elements of sections not exported yet: index -> [{anchor, id}].
  const pending = new Map()
  let refs = 0

  // Where an internal href points in the exported book: 'NNNNN.xhtml' or 'NNNNN.xhtml#id', or null.
  const target = async (href, from) => {
    let r
    try { r = await book().resolveHref(href) } catch (e) { return null }
    if (!r || r.index == null || r.index < 0 || !book().sections[r.index]) return null
    const file = fileOf(r.index)
    if (typeof r.anchor !== 'function') return file
    let id = null
    if (from && from.index === r.index) {
      const el = safe(() => r.anchor(from.doc))
      id = anchorId(el)
      if (el && !id) { id = 'zen-ref-' + (++refs); el.id = id }
    } else {
      const doc = await cachedDoc(r.index)
      const el = doc ? safe(() => r.anchor(doc)) : null
      id = anchorId(el)
      if (el && !id && (!from || r.index > from.index)) {
        id = 'zen-ref-' + (++refs)
        if (!pending.has(r.index)) pending.set(r.index, [])
        pending.get(r.index).push({ anchor: r.anchor, id })
      }
    }
    return id ? file + '#' + id : file
  }
  const safe = f => { try { return f() } catch (e) { return null } }

  // ---- resources -------------------------------------------------------------------------

  const TYPES = {
    'image/jpeg': 'jpg', 'image/png': 'png', 'image/gif': 'gif', 'image/webp': 'webp', 'image/svg+xml': 'svg',
    'image/bmp': 'bmp', 'text/css': 'css', 'font/ttf': 'ttf', 'font/otf': 'otf', 'font/woff': 'woff',
    'font/woff2': 'woff2', 'audio/mpeg': 'mp3', 'video/mp4': 'mp4',
  }
  // MOBI resources come without a type.
  const sniff = bytes => {
    const b = i => bytes[i], ascii = (i, n) => String.fromCharCode.apply(null, bytes.subarray(i, i + n))
    if (b(0) === 0xFF && b(1) === 0xD8) return 'image/jpeg'
    if (b(0) === 0x89 && ascii(1, 3) === 'PNG') return 'image/png'
    if (ascii(0, 3) === 'GIF') return 'image/gif'
    if (ascii(0, 4) === 'RIFF' && ascii(8, 4) === 'WEBP') return 'image/webp'
    if (ascii(0, 2) === 'BM') return 'image/bmp'
    if (ascii(0, 4) === 'wOFF') return 'font/woff'
    if (ascii(0, 4) === 'wOF2') return 'font/woff2'
    if (ascii(0, 4) === 'OTTO') return 'font/otf'
    if (b(0) === 0 && b(1) === 1 && b(2) === 0 && b(3) === 0) return 'font/ttf'
    if (ascii(0, 3) === 'ID3' || (b(0) === 0xFF && (b(1) & 0xE0) === 0xE0)) return 'audio/mpeg'
    const head = ascii(0, Math.min(bytes.length, 256))
    if (/<svg[\s>]/.test(head)) return 'image/svg+xml'
    return ''
  }
  const base64 = bytes => {
    let s = ''
    for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000))
    return btoa(s)
  }

  // url -> Promise<'res/N.ext' | null>; every resource is written once, by the section that
  // first uses it (its result carries it).
  const resources = new Map()
  const byContent = new Map()
  let resourceCount = 0
  const resource = (url, out) => {
    if (resources.has(url)) return resources.get(url)
    const promise = (async () => {
      try {
        const res = await fetch(url)
        const bytes = new Uint8Array(await res.arrayBuffer())
        let type = (res.headers.get('content-type') || '').split(';')[0].trim().toLowerCase()
        if (!TYPES[type]) type = sniff(bytes) || type
        if (type === 'image/jpg') type = 'image/jpeg'
        if (!TYPES[type]) return null
        // The same picture or font often comes under several blob: URLs: keep one copy.
        const css = type === 'text/css' ? await rewriteCss(new TextDecoder().decode(bytes), out, '') : null
        const content = css != null ? new TextEncoder().encode(css) : bytes
        const digest = base64(new Uint8Array(await crypto.subtle.digest('SHA-256', content)))
        if (byContent.has(digest)) return byContent.get(digest)
        const name = 'res/' + (++resourceCount) + '.' + TYPES[type]
        byContent.set(digest, name)
        out.push(css != null ? { name, type, text: css } : { name, type, data: base64(bytes) })
        return name
      } catch (e) {
        console.warn('zenExport resource', e)
        return null
      }
    })()
    resources.set(url, promise)
    return promise
  }
  const embedded = url => /^(blob|data):/i.test(url || '')

  // CSS in res/ refers to its neighbours by name; CSS in a section (text/) by '../res/'.
  const rewriteCss = async (css, out, prefix) => {
    const urls = new Set()
    css.replace(/url\(\s*(['"]?)((?:blob|data):[^'")]+)\1\s*\)/gi, (m, q, u) => { urls.add(u); return m })
    css.replace(/@import\s+(['"])(blob:[^'"]+)\1/gi, (m, q, u) => { urls.add(u); return m })
    const names = new Map()
    for (const u of urls) names.set(u, await resource(u, out))
    const swap = u => {
      const n = names.get(u)
      return n ? prefix + n.slice('res/'.length) : ''
    }
    return css
      .replace(/url\(\s*(['"]?)((?:blob|data):[^'")]+)\1\s*\)/gi, (m, q, u) => 'url("' + swap(u) + '")')
      .replace(/@import\s+(['"])(blob:[^'"]+)\1/gi, (m, q, u) => '@import "' + swap(u) + '"')
  }

  // ---- meta ------------------------------------------------------------------------------

  window.zenExportMeta = async key => {
    const b = book(), sections = b.sections || []
    const toc = []
    const visit = async (items, level) => {
      for (const item of items || []) {
        const href = item.href ? await target(item.href, null) : null
        toc.push({ label: norm(item.label), href, level })
        await visit(item.subitems, level + 1)
      }
    }
    try { await visit(b.toc, 1) } catch (e) { console.warn('zenExport toc', e) }
    let language = (b.metadata || {}).language
    if (Array.isArray(language)) language = language[0]
    await send(key, {
      count: sections.length,
      sections: sections.map(s => ({ load: !!(s && (s.load || s.createDocument)), linear: !(s && s.linear === 'no') })),
      toc,
      language: typeof language === 'string' ? language : '',
    })
    return true
  }

  // ---- one section as XHTML --------------------------------------------------------------

  window.zenExportSection = async (key, index) => {
    const out = { html: null, heading: '', resources: [] }
    try {
      const doc = await loadDoc(index)
      if (!doc || !doc.documentElement) return send(key, out)
      const from = { index, doc }

      for (const el of doc.querySelectorAll('script, base, meta[http-equiv]')) el.remove()
      for (const el of doc.querySelectorAll('[aid]')) {
        if (!el.id) el.id = 'aid-' + el.getAttribute('aid')
        el.removeAttribute('aid')
      }
      for (const { anchor, id } of pending.get(index) || []) {
        const el = safe(() => anchor(doc))
        if (el && !el.id) el.id = id
        else if (el) el.parentNode && el.parentNode.insertBefore(Object.assign(doc.createElementNS(XHTML, 'span'), { id }), el)
      }
      pending.delete(index)

      // Resources, in document order.
      for (const link of doc.querySelectorAll('link[href]')) {
        const href = link.getAttribute('href')
        // Anything but a stylesheet the book carries points nowhere in the export (some books
        // even have placeholders like "XXXXXXXXXXXXXXXX" here).
        if (!/stylesheet/i.test(link.getAttribute('rel') || '') || !embedded(href)) { if (!/^https?:/i.test(href)) link.remove(); continue }
        const name = await resource(href, out.resources)
        if (name) link.setAttribute('href', '../' + name); else link.remove()
      }
      for (const style of doc.querySelectorAll('style')) style.textContent = await rewriteCss(style.textContent, out.resources, '../res/')
      for (const el of doc.querySelectorAll('[style]')) {
        const s = el.getAttribute('style')
        if (/url\(/i.test(s)) el.setAttribute('style', await rewriteCss(s, out.resources, '../res/'))
      }
      const swapAttr = async (el, attr, ns) => {
        const value = ns ? el.getAttributeNS(ns, attr) : el.getAttribute(attr)
        if (value == null || /^https?:/i.test(value)) return
        // A relative path the book never resolved (a picture left out of the file): drop it.
        if (!embedded(value)) { if (attr === 'src' && el.localName === 'img') el.remove(); else if (ns) el.removeAttributeNS(ns, attr); else el.removeAttribute(attr); return }
        const name = await resource(value, out.resources)
        if (name) { if (ns) el.setAttributeNS(ns, 'xlink:' + attr, '../' + name); else el.setAttribute(attr, '../' + name) }
        else if (ns) el.removeAttributeNS(ns, attr)
        else el.removeAttribute(attr)
      }
      for (const el of doc.querySelectorAll('img[src], source[src], video[src], audio[src], embed[src]')) await swapAttr(el, 'src')
      for (const el of doc.querySelectorAll('video[poster]')) await swapAttr(el, 'poster')
      for (const el of doc.querySelectorAll('object[data]')) await swapAttr(el, 'data')
      for (const el of doc.getElementsByTagNameNS('http://www.w3.org/2000/svg', 'image')) {
        await swapAttr(el, 'href', 'http://www.w3.org/1999/xlink')
        await swapAttr(el, 'href')
      }
      for (const el of doc.querySelectorAll('img')) el.removeAttribute('recindex')
      for (const el of doc.querySelectorAll('[mediarecindex]')) el.removeAttribute('mediarecindex')

      // Links inside the book.
      for (const a of doc.querySelectorAll('a[href]')) {
        const href = a.getAttribute('href')
        a.removeAttribute('filepos')
        if (/^(https?|mailto|tel|ftp):/i.test(href)) continue
        if (embedded(href)) { const name = await resource(href, out.resources); if (name) a.setAttribute('href', '../' + name); else a.removeAttribute('href'); continue }
        const to = href.startsWith('#') && doc.getElementById(href.slice(1)) ? fileOf(index) + href : await target(href, from)
        if (to) a.setAttribute('href', to); else a.removeAttribute('href')
      }

      let head = doc.querySelector('head')
      if (!head) { head = doc.createElementNS(XHTML, 'head'); doc.documentElement.insertBefore(head, doc.documentElement.firstChild) }
      let title = head.querySelector('title')
      const heading = norm((doc.querySelector('h1, h2, h3') || {}).textContent)
      if (!title) { title = doc.createElementNS(XHTML, 'title'); head.insertBefore(title, head.firstChild) }
      if (!norm(title.textContent)) title.textContent = heading || ''
      out.heading = heading || norm(title.textContent)

      let html = new XMLSerializer().serializeToString(doc.documentElement)
      if (!/^<html[^>]*xmlns=/.test(html)) html = html.replace(/^<html/, '<html xmlns="' + XHTML + '"')
      out.html = html
    } catch (e) {
      console.warn('zenExportSection', index, e)
    }
    return send(key, out)
  }

  // ---- one section as plain text ---------------------------------------------------------

  const BLOCK = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd,td,th,figcaption,div,section,article,aside'
  window.zenExportText = async (key, index) => {
    const out = { paragraphs: [] }
    try {
      const section = book().sections[index]
      if (!section || !section.createDocument) return send(key, out)
      const doc = await section.createDocument()
      const body = doc && doc.body
      if (!body) return send(key, out)
      const all = norm(body.textContent)
      let covered = 0
      for (const el of body.querySelectorAll(BLOCK)) {
        if (el.querySelector(BLOCK)) continue
        const t = el.localName === 'pre' ? (el.textContent || '').replace(/\s+$/, '') : norm(el.textContent)
        if (!t) continue
        out.paragraphs.push(t)
        covered += t.length
      }
      // Text outside leaf blocks (bare <body> text, odd markup): keep it whole.
      if (covered < all.length * 0.5) out.paragraphs = all ? [all] : []
    } catch (e) {
      console.warn('zenExportText', index, e)
    }
    return send(key, out)
  }
  return true
})()
