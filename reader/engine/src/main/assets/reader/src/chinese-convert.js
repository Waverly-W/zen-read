// Zen Read addition (not part of foliate-js): Simplified <-> Traditional Chinese
// conversion of the text the reader shows.
//
// Tables live in ../opencc/{s2t,t2s}.txt, generated from OpenCC (Apache-2.0) by
// reader/engine/tools/build_opencc_tables.py; see ../UPSTREAM.md for the pinned commit.
//
// Hard rule: a text node's length (in UTF-16 code units) never changes. CFIs, saved
// positions, highlights, search hits and read-aloud offsets all address characters by
// offset, so conversion only swaps characters in place. The tables only hold mappings
// whose source and target have the same UTF-16 length, and convertText() checks the
// result again before anything is written.
//
// Documents are converted
// - as each section document loads, before it is styled and paginated (paginator.js
//   View.load and book.js readingFeaturesDocHandler call prepareReaderText), and
// - when created off screen through section.createDocument() (search, read-aloud
//   look-ahead, translation, image gallery), see wrapSectionDocuments().
// Changing the mode rewrites the documents on screen with range-preserving edits, so
// drawn highlights, the selection and the speech cursor stay on the same characters.

const MODES = ['s2t', 't2s']
const tables = new Map() // mode -> Promise<table>
let active = { mode: 'off', table: null }
let generation = 0

// Block element -> { source, shown }: its text before conversion and what we wrote.
const converted = new WeakMap()

export const normalizeChineseMode = mode => MODES.includes(mode) ? mode : 'off'

export const chineseMode = () => active.mode

const isHigh = c => c >= 0xD800 && c <= 0xDBFF
const isLow = c => c >= 0xDC00 && c <= 0xDFFF

/** Parses a `source<TAB>target` table; lines starting with `#` are comments. */
export const parseTable = text => {
  const chars = new Map(), phrases = new Map(), longest = new Map()
  for (const line of text.split('\n')) {
    if (!line || line[0] === '#') continue
    const tab = line.indexOf('\t')
    if (tab <= 0) continue
    const from = line.slice(0, tab), to = line.slice(tab + 1).replace(/\r$/, '')
    // Never trust the data with the length rule.
    if (from.length !== to.length) continue
    const single = from.length === 1 || (from.length === 2 && isHigh(from.charCodeAt(0)))
    if (single) chars.set(from, to)
    else {
      phrases.set(from, to)
      longest.set(from[0], Math.max(longest.get(from[0]) ?? 0, from.length))
    }
  }
  return { chars, phrases, longest }
}

/**
 * Converts [text] with [table]: longest phrase match first, then single characters.
 * The result always has the same length as [text].
 */
export const convertText = (text, table) => {
  if (!table || !text) return text
  const n = text.length
  let parts = null, last = 0, i = 0
  const replace = (at, size, to) => {
    if (to === text.slice(at, at + size)) return
    parts ??= []
    parts.push(text.slice(last, at), to)
    last = at + size
  }
  while (i < n) {
    const c = text.charCodeAt(i)
    // Nothing below the CJK radicals block is ever converted.
    if (c < 0x2E80) { i++; continue }
    const max = table.longest.get(text[i])
    if (max) {
      let matched = 0
      for (let len = Math.min(max, n - i); len >= 2; len--) {
        const to = table.phrases.get(text.slice(i, i + len))
        if (to === undefined) continue
        // Do not split a surrogate pair at the end of the phrase.
        if (isLow(text.charCodeAt(i + len)) && isHigh(text.charCodeAt(i + len - 1))) continue
        replace(i, len, to)
        matched = len
        break
      }
      if (matched) { i += matched; continue }
    }
    const size = isHigh(c) && i + 1 < n && isLow(text.charCodeAt(i + 1)) ? 2 : 1
    const to = table.chars.get(text.slice(i, i + size))
    if (to !== undefined) replace(i, size, to)
    i += size
  }
  if (!parts) return text
  parts.push(text.slice(last))
  const result = parts.join('')
  return result.length === n ? result : text
}

const loadTable = mode => {
  let promise = tables.get(mode)
  if (!promise) {
    promise = fetch(new URL(`../opencc/${mode}.txt`, import.meta.url))
      .then(res => {
        if (!res.ok) throw new Error(`Chinese conversion table: HTTP ${res.status}`)
        return res.text()
      })
      .then(parseTable)
    // Allow a retry after a failed load.
    promise.catch(() => tables.delete(mode))
    tables.set(mode, promise)
  }
  return promise
}

/**
 * Switches the mode, loading its table on first use. Resolves to true when this call's
 * mode is now active (false when a later call replaced it or the table failed to load).
 */
export const setChineseMode = async mode => {
  const wanted = normalizeChineseMode(mode)
  const id = ++generation
  if (wanted === 'off') {
    active = { mode: 'off', table: null }
    return true
  }
  try {
    const table = await loadTable(wanted)
    if (id !== generation) return false
    active = { mode: wanted, table }
    return true
  } catch (error) {
    console.warn(error)
    if (id === generation) active = { mode: 'off', table: null }
    return false
  }
}

/** Converts a search query or other loose text with the active mode. */
export const convertChineseText = text => convertText(text, active.table)

const SKIP = new Set(['script', 'style', 'textarea', 'svg', 'math'])

const textNodes = doc => {
  const root = doc?.body
  if (!root) return []
  const walker = doc.createTreeWalker(root, 4 /* SHOW_TEXT */)
  const nodes = []
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    let el = node.parentElement, skip = false
    while (el && el !== root) {
      if (SKIP.has(el.localName)) { skip = true; break }
      el = el.parentElement
    }
    if (!skip) nodes.push(node)
  }
  return nodes
}

// Above this much copying a node is simply reassigned (live ranges inside it may move).
const LIVE_EDIT_BUDGET = 20_000_000

/**
 * Rewrites [node] to [next] (same length). With [live], each changed code unit is
 * inserted before the old one, then the old one is deleted. Per the DOM "replace data"
 * rules this leaves every live range boundary in the node at the same offset; a single
 * replaceData() would move boundaries inside the replaced run to its start.
 */
const writeText = (node, next, live) => {
  const current = node.data
  if (current === next) return
  if (current.length !== next.length) return
  if (!live) { node.data = next; return }
  let changes = 0
  for (let i = 0; i < next.length; i++) if (current.charCodeAt(i) !== next.charCodeAt(i)) changes++
  if (changes * current.length > LIVE_EDIT_BUDGET) { node.data = next; return }
  for (let i = 0; i < next.length; i++) {
    if (current.charCodeAt(i) === next.charCodeAt(i)) continue
    node.insertData(i, next[i])
    node.deleteData(i + 1, 1)
  }
}

// Phrases are matched across the text nodes of one block, and the source text is kept per
// block, because pagination later splits text into one node per CJK character
// (text-page-layout.js modu-page-run) and those new nodes carry no state of their own.
const BLOCKS = 'p,li,blockquote,pre,td,th,dt,dd,h1,h2,h3,h4,h5,h6,div,section,article,aside,' +
  'header,footer,nav,figure,figcaption,caption,rt,rp,body'

/**
 * The block's unconverted text. If its text was rewritten by someone else after we wrote it
 * (a same-length edit such as vertical-text quote marks), their characters win where they
 * differ; after a length change the current text becomes the source.
 */
const sourceOf = (state, data) => {
  if (!state) return data
  if (state.shown === data) return state.source
  if (state.shown.length !== data.length || state.source.length !== data.length) return data
  let out = ''
  for (let i = 0; i < data.length; i++)
    out += data[i] === state.shown[i] ? state.source[i] : data[i]
  return out
}

const endsInHigh = s => isHigh(s.charCodeAt(s.length - 1))

const convertBlock = (block, nodes, table, live) => {
  const state = converted.get(block)
  if (!table && !state) return
  const data = nodes.map(node => node.data)
  const current = data.join('')
  const source = sourceOf(state, current)
  let next = convertText(source, table)
  if (next.length !== current.length) return
  // Hand each node its own slice; never split a surrogate pair between two nodes.
  let at = 0
  let parts = data.map(({ length }) => next.slice(at, at += length))
  at = 0
  const sources = data.map(({ length }) => source.slice(at, at += length))
  if (parts.some((part, i) => endsInHigh(part) !== endsInHigh(sources[i]))) {
    parts = sources.map(part => convertText(part, table))
    next = parts.join('')
  }
  nodes.forEach((node, i) => writeText(node, parts[i], live))
  if (next === source) converted.delete(block)
  else converted.set(block, { source, shown: next })
}

/** Applies the active mode to every text node of [doc]. */
export const convertDocument = (doc, { live = false } = {}) => {
  const { table } = active
  const blocks = new Map()
  for (const node of textNodes(doc)) {
    const block = node.parentElement?.closest(BLOCKS) ?? doc.body
    const list = blocks.get(block)
    if (list) list.push(node)
    else blocks.set(block, [node])
  }
  for (const [block, nodes] of blocks) convertBlock(block, nodes, table, live)
}

/** Hook for freshly loaded section documents, before styling and pagination. */
export const prepareReaderText = doc => {
  if (active.table) convertDocument(doc)
}

/** Converts documents that sections create off screen (search, read aloud, ...). */
export const wrapSectionDocuments = book => {
  for (const section of book?.sections ?? []) for (const name of ['createDocument', 'createSearchDocument']) {
    const original = section[name]
    if (typeof original !== 'function' || original.__zenChinese) continue
    const wrapped = async (...args) => {
      const doc = await original.apply(section, args)
      try { if (doc?.body) prepareReaderText(doc) } catch (error) { console.warn(error) }
      return doc
    }
    wrapped.__zenChinese = true
    section[name] = wrapped
  }
}
