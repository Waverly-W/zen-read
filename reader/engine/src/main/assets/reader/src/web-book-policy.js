// Zen Read Web-only policy. cssAst is a fixed trusted host injection, never book data.
import { resolveArchivePath, ARCHIVE_LIMITS, checkAbort } from './web-archive.js'
export const WEB_BOOK_CSP = "default-src 'none'; script-src 'none'; connect-src 'none'; img-src blob:; font-src blob:; media-src 'none'; style-src blob: 'unsafe-inline'; frame-src 'none'; object-src 'none'; form-action 'none'; base-uri 'none'"
const error = code => { throw new Error(code) }
const TYPES = { css: 'text/css', xhtml: 'application/xhtml+xml', html: 'text/html', htm: 'text/html',
  svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif',
  webp: 'image/webp', avif: 'image/avif', bmp: 'image/bmp', woff: 'font/woff', woff2: 'font/woff2',
  ttf: 'font/ttf', otf: 'font/otf' }
const allowedTypes = new Set(Object.values(TYPES))
const functions = new Set(('var env calc min max clamp rgb rgba hsl hsla hwb lab lch oklab oklch color color-mix ' +
  'light-dark linear-gradient radial-gradient conic-gradient repeating-linear-gradient repeating-radial-gradient ' +
  'repeating-conic-gradient translate translatex translatey translatez translate3d scale scalex scaley scalez scale3d ' +
  'rotate rotatex rotatey rotatez rotate3d skew skewx skewy matrix matrix3d perspective cubic-bezier steps ' +
  'format local tech attr counter counters symbols rect inset circle ellipse polygon path ' +
  'blur brightness contrast drop-shadow grayscale hue-rotate invert opacity saturate sepia ' +
  'image-set -webkit-image-set type selector is where not has nth-child nth-last-child lang dir ' +
  'supports layer fit-content repeat minmax anchor anchor-size round mod rem abs sign pow sqrt hypot log exp sin cos tan asin acos atan atan2').split(' '))
const atRules = new Set(['media', 'supports', 'font-face', 'page', 'keyframes', '-webkit-keyframes', 'layer', 'container', 'charset'])
const external = raw => {
  if (typeof raw !== 'string' || /[\x00-\x20\x7f\\]/.test(raw) || !/^https?:\/\//i.test(raw)) return false
  try { const u = new URL(raw); return !u.username && !u.password && ['http:', 'https:'].includes(u.protocol) } catch { return false }
}
export function createWebBookPolicy({ archive, cssAst, signal = undefined }) {
  if (!archive || !cssAst || !['parse', 'walk', 'generate'].every(k => typeof cssAst[k] === 'function')) error('INVALID_WEB_POLICY')
  const urls = new Set(), cache = new Map(), manifest = new Map()
  let dead = false, readBlob = name => archive.get(name)
  const check = () => { checkAbort(signal); if (dead) error('BOOK_CLOSED') }
  const decodedName = value => cssAst.ident?.decode ? cssAst.ident.decode(value).toLowerCase() : value.toLowerCase()
  const canonical = (raw, base = '') => {
    check()
    const path = resolveArchivePath(raw, base)
    if (!archive.has(path)) error('MISSING_ARCHIVE_RESOURCE')
    return path
  }
  const createURL = (data, type) => {
    check()
    const blob = data instanceof Blob ? new Blob([data], { type: type || data.type }) : new Blob([data], { type })
    if (blob.size > ARCHIVE_LIMITS.resource) error('RESOURCE_LIMIT')
    const url = URL.createObjectURL(blob)
    urls.add(url)
    return url
  }
  const revoke = url => { if (urls.delete(url)) URL.revokeObjectURL(url) }
  const typeOf = path => manifest.get(path) || TYPES[path.split('.').pop().toLowerCase()]
  const parseCSS = (source, context) => {
    if (typeof source !== 'string' || source.length > ARCHIVE_LIMITS.resource) error('CSS_LIMIT')
    let bad = false
    const ast = cssAst.parse(source, { context, parseValue: true, parseCustomProperty: true,
      parseAtrulePrelude: true, parseRulePrelude: true, positions: false, onParseError: () => { bad = true } })
    let count = 0, depth = 0
    cssAst.walk(ast, { enter(node) {
      if (++count > 100000 || ++depth > 128 || node.type === 'Raw') bad = true
    }, leave() { depth-- } })
    if (bad) error('INVALID_CSS')
    return ast
  }
  async function rewriteCSS(source, base, context = 'stylesheet', parents = []) {
    check()
    const ast = parseCSS(source, context)
    const imports = [], references = [], stack = []
    cssAst.walk(ast, { enter(node, item, list) {
      const parent = stack.at(-1)
      stack.push(node)
      if (node.type === 'Atrule') {
        const name = decodedName(node.name)
        if (name === 'import') imports.push({ node, item, list })
        else if (!atRules.has(name)) error('UNSUPPORTED_CSS_AT_RULE')
      }
      if (node.type === 'Declaration' && ['behavior', '-moz-binding'].includes(decodedName(node.property))) error('UNSAFE_CSS')
      if (node.type === 'Function' && !functions.has(decodedName(node.name))) error('UNSUPPORTED_CSS_FUNCTION')
      if (node.type === 'Url' && !stack.some(p => p.type === 'Atrule' && decodedName(p.name) === 'import')) references.push(node)
      if (node.type === 'String' && parent?.type === 'Function' &&
          ['image-set', '-webkit-image-set'].includes(decodedName(parent.name))) references.push(node)
      if (node.type === 'String' && stack.some(p =>
          p.type === 'Declaration' && decodedName(p.property).startsWith('--') ||
          p.type === 'Function' && decodedName(p.name) === 'var'))
        error('UNSUPPORTED_CSS_VARIABLE_STRING')
      // Dynamic attr() and variable strings must not manufacture unchecked image-set URLs.
      if (node.type === 'Function' && decodedName(node.name) === 'attr') error('UNSAFE_CSS_ATTR')
    }, leave() { stack.pop() } })
    for (const { node, item, list } of imports) {
      check()
      if (!list || !item || node.block || !node.prelude) error('UNSUPPORTED_CSS_IMPORT')
      const children = [...node.prelude.children]
      const first = children.shift()
      if (!first || !['Url', 'String'].includes(first.type)) error('INVALID_CSS_IMPORT')
      const path = canonical(first.value, base)
      if (parents.includes(path) || path === base || parents.length >= 16 || typeOf(path) !== 'text/css') error('CSS_IMPORT_CYCLE')
      const blob = await readBlob(path)
      if (!blob) error('MISSING_ARCHIVE_RESOURCE')
      let rewritten = await rewriteCSS(await blob.text(), path, 'stylesheet', [...parents, base])
      if (children.length) {
        // Only media-query tails are supported; layer()/supports() import syntax is rejected explicitly.
        if (children.some(n => n.type === 'Function' || n.type === 'Identifier' && ['layer', 'supports'].includes(decodedName(n.name)))) error('UNSUPPORTED_CSS_IMPORT')
        const tail = children.map(n => cssAst.generate(n)).join(' ')
        rewritten = `@media ${tail}{${rewritten}}`
      }
      const replacement = parseCSS(rewritten, 'stylesheet')
      list.insertList(replacement.children, item)
      list.remove(item)
    }
    for (const node of references) {
      check()
      node.value = await resolveResource(node.value, base, parents)
    }
    return cssAst.generate(ast)
  }
  async function inlineRaster(raw) {
    const match = /^data:(image\/(?:png|jpeg|gif|webp));base64,([a-z0-9+/]*={0,2})$/i.exec(raw)
    if (!match || match[2].length > ARCHIVE_LIMITS.resource * 4 / 3 + 4) error('UNSAFE_DATA_RESOURCE')
    let bytes
    try { bytes = Uint8Array.from(atob(match[2]), c => c.charCodeAt(0)) } catch { error('UNSAFE_DATA_RESOURCE') }
    const type = match[1].toLowerCase()
    const ok = type === 'image/png' ? bytes.slice(0, 8).join(',') === '137,80,78,71,13,10,26,10'
      : type === 'image/jpeg' ? bytes[0] === 255 && bytes[1] === 216 && bytes[2] === 255
      : type === 'image/gif' ? new TextDecoder().decode(bytes.slice(0, 6)).match(/^GIF8[79]a$/)
      : new TextDecoder().decode(bytes.slice(0, 4)) === 'RIFF' && new TextDecoder().decode(bytes.slice(8, 12)) === 'WEBP'
    if (!ok) error('INVALID_RASTER_RESOURCE')
    return createURL(bytes, type)
  }
  async function resolveResource(raw, base, parents = []) {
    check()
    if (raw.startsWith('#')) {
      if (/[\x00-\x20\x7f]/.test(raw) || raw.length > 16384) error('INVALID_FRAGMENT')
      return raw
    }
    if (/^data:/i.test(raw)) return inlineRaster(raw)
    const path = canonical(raw, base)
    const fragment = raw.includes('#') ? raw.slice(raw.indexOf('#')) : ''
    if (path === base) {
      if (fragment) return fragment
      error('RESOURCE_CYCLE')
    }
    if (parents.includes(path) || parents.length >= 32) error('RESOURCE_CYCLE')
    if (!cache.has(path)) {
      const work = (async () => {
        const type = typeOf(path)
        if (!allowedTypes.has(type)) error('UNSUPPORTED_RESOURCE_TYPE')
        const blob = await readBlob(path)
        check()
        if (!blob || blob.size > ARCHIVE_LIMITS.resource) error('MISSING_ARCHIVE_RESOURCE')
        if (type === 'text/css') return createURL(await rewriteCSS(await blob.text(), path, 'stylesheet', [...parents, base]), type)
        if (['image/svg+xml', 'application/xhtml+xml', 'text/html'].includes(type)) {
          const doc = await parseDocument(await blob.text(), type, path, [...parents, base])
          return createURL(new XMLSerializer().serializeToString(doc), type)
        }
        return createURL(blob, type)
      })()
      cache.set(path, work)
    }
    return await cache.get(path) + fragment
  }
  function navigation(raw, base = '') {
    const path = canonical(raw, base)
    return path + (raw.includes('#') ? raw.slice(raw.indexOf('#')) : '')
  }
  async function parseDocument(source, type, base, parents = []) {
    check()
    if (typeof source !== 'string' || source.length > ARCHIVE_LIMITS.resource) error('DOM_LIMIT')
    if (type !== 'text/html') {
      if (!['application/xhtml+xml', 'image/svg+xml'].includes(type)) error('UNSUPPORTED_DOCUMENT_TYPE')
      return sanitizeDocument(new DOMParser().parseFromString(source, type), base, parents)
    }
    // HTML DOMParser may fetch images before sanitization. Template parsing has no active
    // browsing context: even nested templates are cleaned before any nodes are adopted.
    const template = document.createElement('template')
    template.innerHTML = source
    await sanitizeDocument(template.content, base, parents)
    // Fragment parsing intentionally ignores html/head/body wrappers. Recover only their
    // inert presentation attributes; native HTML parsing still interprets attribute values.
    // This bounded wrapper locator is not a content sanitizer or a CSS tokenizer.
    const wrappers = new Map()
    for (const tag of ['html', 'head', 'body']) {
      const opening = new RegExp(`<${tag}\\b(?:[^<>\"']|\"[^\"]*\"|'[^']*')*>`, 'i').exec(source)?.[0]
      if (!opening) continue
      const attributes = document.createElement('template')
      attributes.innerHTML = opening.replace(new RegExp(`^<${tag}`, 'i'), '<div') + '</div>'
      const element = attributes.content.firstElementChild
      if (!element) continue
      for (const attr of [...element.attributes])
        if (!['lang', 'xml:lang', 'dir', 'class', 'id', 'style'].includes(attr.name.toLowerCase())) element.removeAttributeNode(attr)
      await sanitizeDocument(attributes.content, base, parents)
      wrappers.set(tag, [...element.attributes].map(attr => [attr.name, attr.value]))
    }
    check()
    const doc = document.implementation.createHTMLDocument('')
    doc.head.textContent = ''; doc.body.textContent = ''
    for (const [tag, attrs] of wrappers) for (const [name, value] of attrs)
      (tag === 'html' ? doc.documentElement : doc[tag]).setAttribute(name, value)
    const csp = doc.createElement('meta')
    csp.setAttribute('http-equiv', 'Content-Security-Policy'); csp.setAttribute('content', WEB_BOOK_CSP)
    doc.head.append(csp)
    for (const node of [...template.content.childNodes]) {
      const headNode = node.nodeType === 1 && ['title', 'meta', 'link', 'style'].includes(node.localName)
      ;(headNode ? doc.head : doc.body).append(node)
    }
    return doc
  }
  async function sanitizeDocument(doc, base, parents = [], budget = { nodes: 0 }, nesting = 0) {
    check()
    const fragment = doc.nodeType === 11
    if (!fragment && (!doc.documentElement || doc.querySelector('parsererror'))) error('INVALID_BOOK_DOCUMENT')
    const nodes = [...doc.querySelectorAll('*')]
    budget.nodes += nodes.length
    if (budget.nodes > 100000 || nesting > 128) error('DOM_LIMIT')
    for (const el of nodes) {
      let depth = 0
      for (let p = el; p; p = p.parentElement) if (++depth > 128) error('DOM_LIMIT')
      if (el.localName.toLowerCase() === 'template') {
        // Nested template trees are inert, but may later be moved by a browser consumer.
        await sanitizeDocument(el.content, base, parents, budget, nesting + 1)
      }
      if (['script', 'iframe', 'frame', 'object', 'embed', 'base', 'foreignobject', 'animate', 'animatemotion',
        'animatetransform', 'set', 'discard', 'audio', 'video', 'source', 'track', 'form', 'input', 'button',
        'textarea', 'select', 'portal', 'fencedframe'].includes(el.localName.toLowerCase())) { el.remove(); continue }
      if (el.localName === 'meta' && el.hasAttribute('http-equiv')) { el.remove(); continue }
      if (el.localName === 'link' && el.getAttribute('rel')?.toLowerCase() !== 'stylesheet') { el.remove(); continue }
      for (const attr of [...el.attributes]) {
        const name = attr.name.toLowerCase()
        if (name.startsWith('on') || ['srcdoc', 'srcset', 'imagesrcset', 'ping', 'action', 'formaction', 'target', 'download',
          'background', 'manifest', 'codebase', 'archive', 'profile', 'longdesc', 'usemap', 'autofocus', 'xml:base'].includes(name)) {
          el.removeAttributeNode(attr); continue
        }
        if (name === 'style') { el.setAttribute(name, await rewriteCSS(attr.value, base, 'declarationList', parents)); continue }
        if (['href', 'xlink:href', 'src', 'poster'].includes(name)) {
          if (el.localName === 'a' && (name === 'href' || name === 'xlink:href')) {
            if (!external(attr.value)) navigation(attr.value, base)
            // The view resolves a relative link once against its section; don't prepend its base twice.
            if (name === 'xlink:href') el.removeAttributeNode(attr)
            el.setAttribute('href', attr.value)
          } else el.setAttribute(attr.name, await resolveResource(attr.value, base, parents))
        } else if (['fill', 'stroke', 'filter', 'clip-path', 'mask', 'marker', 'marker-start', 'marker-mid', 'marker-end', 'cursor'].includes(name)) {
          el.setAttribute(attr.name, await rewriteCSS(attr.value, base, 'value', parents))
        }
      }
      if (el.localName === 'style') el.textContent = await rewriteCSS(el.textContent, base, 'stylesheet', parents)
    }
    // XML processing instructions can load styles before HTML meta CSP is interpreted.
    for (const child of [...doc.childNodes]) if (child.nodeType === 7 || child.nodeType === 10) child.remove()
    const head = fragment ? null : doc.head || doc.documentElement.querySelector('head')
    if (head) {
      const csp = doc.createElementNS('http://www.w3.org/1999/xhtml', 'meta')
      csp.setAttribute('http-equiv', 'Content-Security-Policy'); csp.setAttribute('content', WEB_BOOK_CSP)
      head.prepend(csp)
    }
    return doc
  }
  return { rewriteCSS, resolveResource, sanitizeDocument, parseDocument, navigation, canonical, createURL, revoke,
    ownsURL: url => urls.has(url.split('#')[0]),
    resolveHref: (raw, base = '') => external(raw) ? raw : navigation(raw, base),
    configureManifest(items, loader) {
      check()
      if (typeof loader === 'function') readBlob = loader
      for (const item of items) {
        const path = canonical(item.href)
        if (!allowedTypes.has(item.mediaType) && !/\/(?:x-)?(?:javascript|ecmascript)/i.test(item.mediaType)) continue
        manifest.set(path, item.mediaType)
      }
    },
    destroy() { if (dead) return; dead = true; for (const url of urls) URL.revokeObjectURL(url); urls.clear(); cache.clear() },
  }
}
