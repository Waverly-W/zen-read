// Zen Read: the reader's text rules (docs/text-rules.md). Upstream only hid literal matches; this
// adds replacements, regular expressions and hiding a whole paragraph.
//
// The book's text never changes. A matched text node is cut into runs, each a span flagged
// `__moduTextFilter`, which epubcfi.js looks through:
//   data-modu-text-filter="text"    text outside the match, shown as usual
//   data-modu-text-filter="hidden"  matched text, display: none
//   data-modu-text-filter="marker"  before the hidden text of a replacement; draws the new words
//                                   as ::before and holds one empty text node
// So the characters and their order are those of the book, and a CFI means the same place with
// any rules, or none.
import { convertChineseText } from './chinese-convert.js'
import { invalidatePageRuns } from './text-page-layout.js'

/** The same limits as `TextRules` in core:model. */
export const TEXT_RULE_LIMITS = { rules: 100, pattern: 500, replacement: 200, matches: 5000 }

/** How long one regular expression may take on a chapter, and the worker may take to start. */
const RULE_TIMEOUT = 400
const START_TIMEOUT = 4000

const BLOCKS = new Set(('address,article,aside,blockquote,body,caption,center,dd,details,div,dl,dt,' +
  'figcaption,figure,footer,form,h1,h2,h3,h4,h5,h6,header,hr,li,main,nav,ol,p,pre,section,summary,' +
  'table,tbody,td,tfoot,th,thead,tr,ul').split(','))
const SKIP = new Set(['script', 'style', 'textarea', 'template', 'svg', 'math', 'rt', 'rp'])
const MEDIA = 'img,svg,math,video,audio,canvas,table,hr,object,iframe'
/** Hiding one of these would break the layout around it; only its text is hidden. */
const KEEP_BOX = new Set(['body', 'td', 'th', 'tr', 'table', 'caption'])
const XHTML = 'http://www.w3.org/1999/xhtml'

const states = new WeakMap() // doc -> { signature, replaced, hidden }
const prepared = new WeakMap() // doc -> { signature, lengths, result } found by the worker
const styled = new WeakSet()
const slowRules = new Set() // patterns that timed out; not tried again while this page lives

let hooks = { rules: () => [], onStatus: () => {}, onLate: () => {} }

/**
 * `rules()` gives the rules of the open book, `onStatus({status, id})` hears about rules that do
 * not work ('invalid', 'timeout', 'limited', 'unsupported'), and `onLate(doc)` about matches that
 * came after the document was shown.
 */
export const configureTextFilters = value => { hooks = { ...hooks, ...value } }

const escapeRegExp = s => s.replace(/[.*+?^${}()|[\]\\\/]/g, '\\$&')

/**
 * The rules as they are matched. Patterns and replacements follow the Chinese conversion, like a
 * search query, because the text they are compared with is the converted text.
 */
export const resolveTextRules = (raw, convert = convertChineseText) => (Array.isArray(raw) ? raw : [])
  .filter(rule => typeof rule?.pattern === 'string' && rule.pattern.trim() &&
    rule.pattern.length <= TEXT_RULE_LIMITS.pattern)
  .slice(0, TEXT_RULE_LIMITS.rules)
  .map(rule => {
    const regex = rule.regex === true
    const pattern = convert(regex ? rule.pattern : rule.pattern.trim())
    return {
      id: rule.id ?? null,
      // Source files break lines anywhere, so any white space in a literal matches any other.
      source: regex ? pattern : pattern.split(/\s+/).map(escapeRegExp).join('\\s+'),
      regex,
      paragraph: rule.filterMode === 'paragraph',
      replacement: rule.filterMode === 'paragraph' ? ''
        : convert(String(rule.replacement ?? '').slice(0, TEXT_RULE_LIMITS.replacement)),
    }
  })

const activeRules = () => {
  const raw = hooks.rules()
  return raw?.length ? resolveTextRules(raw) : []
}

/**
 * Finds the matches of [rules] in [texts], one string per paragraph. Runs in the worker when a
 * rule is a regular expression, so it must not use anything from outside its own body.
 *
 * Every rule sees the original text, not the result of the rules before it; where matches
 * overlap, the earlier rule wins. `^` and `$` are the ends of the paragraph without its
 * surrounding white space. Empty matches are ignored.
 */
export function matchTextRules(rules, texts, limit, onRule) {
  const groups = new Map(), invalid = []
  let count = 0
  const expand = (template, match) => template.replace(/\\([\s\S])|\$(\d)|\$\{(\w+)\}/g,
    (all, escaped, number, name) => escaped ?? (number != null ? match[number] : match.groups?.[name]) ?? '')
  const bodies = texts.map(text => {
    const lead = text.length - text.trimStart().length
    return { lead, body: text.slice(lead).trimEnd() }
  })
  for (let r = 0; r < rules.length; r++) {
    const rule = rules[r]
    onRule?.(r)
    let regex
    try { regex = new RegExp(rule.source, 'gu') }
    catch (_) {
      // Harmless escapes such as `\-` are errors with the u flag.
      try {
        if (/\\p/i.test(rule.source)) throw _
        regex = new RegExp(rule.source, 'g')
      } catch (_) { invalid.push(r); continue }
    }
    for (let g = 0; g < bodies.length; g++) {
      const { lead, body } = bodies[g]
      if (!body) continue
      let group = groups.get(g)
      if (group?.hide) continue
      regex.lastIndex = 0
      let match
      while ((match = regex.exec(body))) {
        if (!match[0]) { regex.lastIndex += body.codePointAt(regex.lastIndex) > 0xffff ? 2 : 1; continue }
        const start = lead + match.index, end = start + match[0].length
        if (!group) groups.set(g, group = { index: g, hide: false, ranges: [] })
        if (rule.paragraph) { group.hide = true; group.ranges = []; break }
        const { ranges } = group
        let at = ranges.length
        while (at > 0 && ranges[at - 1][0] >= end) at--
        if (at > 0 && ranges[at - 1][1] > start) continue
        ranges.splice(at, 0, [start, end, rule.regex ? expand(rule.replacement, match) : rule.replacement])
        if (++count >= limit) return { groups: [...groups.values()], invalid, limited: true }
      }
    }
  }
  return { groups: [...groups.values()].filter(group => group.hide || group.ranges.length), invalid, limited: false }
}

/**
 * The text of [doc] by paragraph: what lies between the edges of blocks and line breaks. Many
 * books put a whole chapter in one div with a `<br>` after each paragraph.
 */
const collectParagraphs = doc => {
  const paragraphs = []
  let current = null
  const visit = (parent, owner) => {
    for (let node = parent.firstChild; node; node = node.nextSibling) {
      if (node.nodeType === 3 || node.nodeType === 4) {
        if (!current) paragraphs.push(current = { owner, text: '', nodes: [], lineBreak: null })
        current.nodes.push({ node, start: current.text.length })
        current.text += node.data
      } else if (node.nodeType === 1) {
        const name = node.localName
        if (SKIP.has(name) || node.classList?.contains('translated-text')) continue
        if (name === 'br') {
          if (current) current.lineBreak = node
          current = null
        } else if (BLOCKS.has(name)) {
          current = null
          visit(node, node)
          current = null
        } else visit(node, owner)
      }
    }
  }
  visit(doc.body, doc.body)
  return paragraphs.filter(({ text }) => text.trim())
}

// One worker for all documents; its jobs run one after another, so a timeout stops only its own.
let worker = null
let queue = Promise.resolve()
const stopWorker = () => {
  worker?.terminate()
  worker = null
}
const startWorker = () => {
  if (worker) return worker
  const source = `const matchTextRules = ${matchTextRules};
self.onmessage = ({ data }) => self.postMessage({
  result: matchTextRules(data.rules, data.texts, data.limit, rule => self.postMessage({ rule })) })`
  const url = URL.createObjectURL(new Blob([source], { type: 'text/javascript' }))
  try { worker = new Worker(url) }
  finally { setTimeout(() => URL.revokeObjectURL(url), START_TIMEOUT) }
  return worker
}

/** Resolves with `{result}`, `{timeout: ruleIndex}`, or `{error: true}`. */
const runInWorker = (rules, texts) => new Promise(resolve => {
  let rule = -1, timer
  const finish = value => {
    clearTimeout(timer)
    if (!value.result) stopWorker()
    resolve(value)
  }
  const wait = ms => {
    clearTimeout(timer)
    timer = setTimeout(() => finish(rule < 0 ? { error: true } : { timeout: rule }), ms)
  }
  try {
    const current = startWorker()
    current.onerror = () => finish({ error: true })
    current.onmessage = ({ data }) => {
      if (data.result) return finish(data)
      rule = data.rule
      wait(RULE_TIMEOUT)
    }
    wait(START_TIMEOUT)
    current.postMessage({ rules, texts, limit: TEXT_RULE_LIMITS.matches })
  } catch (error) {
    console.warn(error)
    finish({ error: true })
  }
})

const matchInWorker = async (rules, texts) => {
  for (;;) {
    const usable = rules.filter(rule => !slowRules.has(rule.source))
    if (!usable.some(rule => rule.regex)) return report(usable, matchTextRules(usable, texts, TEXT_RULE_LIMITS.matches))
    const { result, timeout } = await runInWorker(usable, texts)
    if (result) return report(usable, result)
    if (timeout == null) {
      hooks.onStatus({ status: 'unsupported', id: null })
      const plain = rules.filter(rule => !rule.regex)
      return report(plain, matchTextRules(plain, texts, TEXT_RULE_LIMITS.matches))
    }
    // Catastrophic backtracking: go on without this rule. A literal cannot be the cause (the
    // machine was busy), but it must not be tried for ever either.
    slowRules.add(usable[timeout].source)
    hooks.onStatus({ status: 'timeout', id: usable[timeout].id })
  }
}

const report = (rules, result) => {
  for (const index of result.invalid) hooks.onStatus({ status: 'invalid', id: rules[index].id })
  if (result.limited) hooks.onStatus({ status: 'limited', id: null })
  return result
}

const isCurrent = (found, signature, paragraphs) => found?.signature === signature &&
  found.lengths.length === paragraphs.length && paragraphs.every(({ text }, i) => text.length === found.lengths[i])

/**
 * Finds the matches of regular expressions in [doc] off the page thread, for the next
 * [applyTextFilters]. Null when there is nothing to wait for.
 */
export const prepareTextFilters = (doc, rules = activeRules()) => {
  if (!doc?.body || !rules.some(rule => rule.regex)) return null
  const signature = JSON.stringify(rules)
  const paragraphs = collectParagraphs(doc)
  if (isCurrent(prepared.get(doc), signature, paragraphs)) return null
  const texts = paragraphs.map(({ text }) => text)
  const work = queue.then(() => matchInWorker(rules, texts)).then(result => {
    prepared.set(doc, { signature, lengths: texts.map(text => text.length), result })
  })
  queue = work.catch(error => console.warn(error))
  return queue
}

/** The text of an original node as its runs hold it now: conversions rewrite the runs. */
const runsText = ({ runs }) => runs.map(run => run.textContent).join('')

const restore = ({ replaced, hidden }) => {
  for (const entry of replaced) {
    const { node, runs } = entry, text = runsText(entry)
    if (text !== node.data && text.length === node.length) node.data = text
    runs[0].replaceWith(node)
    for (const run of runs.slice(1)) run.remove()
  }
  for (const [el, value, priority] of hidden) {
    if (value) el.style.setProperty('display', value, priority)
    else el.style.removeProperty('display')
  }
}

const hideElement = (state, el) => {
  state.hidden.push([el, el.style.getPropertyValue('display'), el.style.getPropertyPriority('display')])
  el.style.setProperty('display', 'none', 'important')
}

const createRun = (doc, kind, text) => {
  const run = doc.createElementNS(XHTML, 'span')
  run.__moduTextFilter = true
  run.setAttribute('data-modu-text-filter', kind)
  run.append(doc.createTextNode(text))
  return run
}

const createMarker = (doc, replacement) => {
  const marker = createRun(doc, 'marker', '')
  marker.setAttribute('data-modu-text', replacement)
  marker.firstChild.__moduText = replacement // read aloud (tts.js)
  if (!styled.has(doc)) {
    styled.add(doc)
    const Sheet = doc.defaultView?.CSSStyleSheet
    if (Sheet && 'adoptedStyleSheets' in doc) {
      const sheet = new Sheet()
      sheet.replaceSync('[data-modu-text]::before { content: attr(data-modu-text) !important; }')
      doc.adoptedStyleSheets = [...doc.adoptedStyleSheets, sheet]
    }
  }
  return marker
}

/** Hides or replaces [ranges] (sorted, apart from each other) of a paragraph's text. */
const cutParagraph = (doc, state, { nodes }, ranges) => {
  const markers = new Map()
  let first = 0
  for (const { node, start } of nodes) {
    const end = start + node.length
    while (first < ranges.length && ranges[first][1] <= start) first++
    if (first === ranges.length) break
    if (!node.length || ranges[first][0] >= end) continue
    const runs = []
    let at = start
    for (let i = first; i < ranges.length && ranges[i][0] < end; i++) {
      const range = ranges[i], from = Math.max(range[0], start), to = Math.min(range[1], end)
      if (from > at) runs.push(createRun(doc, 'text', node.data.slice(at - start, from - start)))
      if (range[2] && !markers.has(range)) {
        const marker = createMarker(doc, range[2])
        markers.set(range, marker)
        runs.push(marker)
      }
      const run = createRun(doc, 'hidden', node.data.slice(from - start, to - start))
      run.style.setProperty('display', 'none', 'important')
      const marker = markers.get(range)
      if (marker) {
        run.__moduReplacedBy = marker
        marker.firstChild.__moduTextEnd = run.firstChild
      }
      runs.push(run)
      at = to
    }
    if (at < end) runs.push(createRun(doc, 'text', node.data.slice(at - start)))
    const ruby = node.parentElement?.closest('ruby')
    node.replaceWith(...runs)
    state.replaced.push({ node, runs })
    // Annotations of hidden characters would be left hanging.
    if (ruby && runs.every(run => run.getAttribute('data-modu-text-filter') !== 'text'))
      for (const el of ruby.querySelectorAll('rt,rp')) hideElement(state, el)
  }
}

const hideParagraph = (doc, state, paragraph, paragraphsIn) => {
  const { owner, text, nodes, lineBreak } = paragraph
  // The whole block goes with its margins, unless it holds more than this paragraph.
  if (paragraphsIn.get(owner) === 1 && !KEEP_BOX.has(owner.localName) && !owner.querySelector(MEDIA)) {
    hideElement(state, owner)
    return
  }
  cutParagraph(doc, state, { nodes }, [[0, text.length, '']])
  if (lineBreak) hideElement(state, lineBreak)
}

const isActive = state => !!state && (state.replaced.length > 0 || state.hidden.length > 0)

/**
 * Shows [doc] through [rules] (default: the open book's). Rules already applied cost nothing.
 * Returns whether the document changed; live ranges in the changed paragraphs are then lost.
 */
export function applyTextFilters(doc, rules = activeRules()) {
  const previous = states.get(doc)
  if (!rules.length && !previous || !doc?.body) return false
  const signature = JSON.stringify(rules)
  if (previous?.signature === signature) return false
  if (previous) restore(previous)
  const state = { signature, replaced: [], hidden: [] }
  states.set(doc, state)
  if (rules.length) {
    const paragraphs = collectParagraphs(doc)
    let result
    if (rules.some(rule => rule.regex)) {
      const found = prepared.get(doc)
      if (isCurrent(found, signature, paragraphs)) result = found.result
      else {
        // Never run a regular expression here. Show the document without them until they are ready.
        state.signature = null
        const plain = rules.filter(rule => !rule.regex)
        result = matchTextRules(plain, paragraphs.map(({ text }) => text), TEXT_RULE_LIMITS.matches)
        void prepareTextFilters(doc, rules)?.then(() => hooks.onLate(doc))
      }
    } else result = report(rules, matchTextRules(rules, paragraphs.map(({ text }) => text), TEXT_RULE_LIMITS.matches))
    if (result.groups.length) {
      const paragraphsIn = new Map()
      for (const { owner } of paragraphs)
        for (let el = owner; el; el = el.parentElement) paragraphsIn.set(el, (paragraphsIn.get(el) ?? 0) + 1)
      for (const { index, hide, ranges } of result.groups) {
        const paragraph = paragraphs[index]
        let rest = '', at = 0
        for (const [start, end, replacement] of ranges) {
          rest += paragraph.text.slice(at, start) + replacement
          at = end
        }
        // Nothing left to read: do not leave an empty line.
        if (hide || !(rest + paragraph.text.slice(at)).trim()) hideParagraph(doc, state, paragraph, paragraphsIn)
        else cutParagraph(doc, state, paragraph, ranges)
      }
    }
  }
  doc.__moduTextReplaced = state.replaced.length > 0
  const changed = isActive(previous) || isActive(state)
  if (changed) invalidatePageRuns(doc)
  return changed
}

export const isTextFiltered = doc => isActive(states.get(doc))

/** The data of the text nodes [doc] has without rules, in order. */
export const originalTexts = doc => {
  const entries = new Map()
  for (const entry of states.get(doc)?.replaced ?? []) entries.set(entry.runs[0], entry)
  const texts = [], runs = new Set()
  for (const entry of entries.values()) for (const run of entry.runs) runs.add(run)
  const visit = parent => {
    for (let node = parent.firstChild; node; node = node.nextSibling) {
      if (node.nodeType === 3) texts.push(node.data)
      else if (node.nodeType !== 1) continue
      else if (!runs.has(node)) visit(node)
      else if (entries.get(node)?.node.nodeType === 3) texts.push(runsText(entries.get(node)))
    }
  }
  if (doc.body) visit(doc.body)
  return texts
}

const hasBox = target => Array.from(target?.getClientRects?.() ?? [])
  .some(rect => rect.width > 0 && rect.height > 0)

/**
 * A place to scroll to for [anchor] (range or element). A position inside hidden text has no box:
 * the replacement stands for it, else the next visible text, else the one before.
 */
export const visibleTextAnchor = (anchor, uncollapse = range => range) => {
  const doc = anchor?.startContainer?.ownerDocument ?? anchor?.ownerDocument
  if (!doc || !isTextFiltered(doc) || hasBox(uncollapse(anchor))) return anchor
  const node = anchor.startContainer ?? anchor
  const marker = (node.nodeType === 1 ? node : node.parentElement)
    ?.closest('[data-modu-text-filter]')?.__moduReplacedBy
  if (marker && hasBox(marker)) return marker
  const walker = doc.createTreeWalker(doc.body, 1 | 4)
  const look = step => {
    walker.currentNode = node
    for (let next = walker[step](); next; next = walker[step]()) {
      if (next.nodeType === 1) {
        if (next.hasAttribute('data-modu-text') && hasBox(next)) return next
        continue
      }
      if (!next.data.trim()) continue
      const range = doc.createRange()
      const at = step === 'nextNode' ? 0 : next.length - 1
      range.setStart(next, at)
      range.setEnd(next, at + 1)
      if (hasBox(range)) return range
      range.selectNodeContents(next)
      if (hasBox(range)) return range
    }
  }
  return look('nextNode') ?? look('previousNode') ?? anchor
}

/**
 * The book's own text of a selection that touches a rule's match, else null. The page shows
 * something else there, but a highlight's text belongs to its CFI.
 */
export const originalRangeText = range => {
  const doc = range.startContainer.ownerDocument, state = states.get(doc)
  if (!isActive(state)) return null
  if (!state.hidden.some(([el]) => range.intersectsNode(el)) &&
      !state.replaced.some(({ runs }) => runs.some(run =>
        run.getAttribute('data-modu-text-filter') !== 'text' && range.intersectsNode(run)))) return null
  const parts = []
  for (const { nodes } of collectParagraphs(doc)) {
    let text = ''
    for (const { node } of nodes) {
      if (!range.intersectsNode(node)) continue
      text += node.data.slice(node === range.startContainer ? range.startOffset : 0,
        node === range.endContainer ? range.endOffset : node.length)
    }
    text = text.replace(/[ \t\r\n]+/g, ' ').trim()
    if (text) parts.push(text)
  }
  return parts.join('\n')
}

/** `innerText` with replacements, which are generated content and not in it (translator.js). */
export const displayedText = element => {
  const markers = element.querySelectorAll('[data-modu-text]')
  if (!markers.length) return element.innerText
  for (const marker of markers) marker.firstChild.data = marker.firstChild.__moduText
  try { return element.innerText }
  finally { for (const marker of markers) marker.firstChild.data = '' }
}
