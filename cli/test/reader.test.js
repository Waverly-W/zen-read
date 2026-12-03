import assert from 'node:assert/strict'
import { writeFile } from 'node:fs/promises'
import path from 'node:path'
import { test } from 'node:test'
import { EventEmitter } from 'node:events'
import { installDom } from '../src/book/dom.js'
import { cellWidth, layoutSection } from '../src/book/layout.js'
import { openBook } from '../src/book/open.js'
import { ReadingSession } from '../src/book/session.js'
import { messages } from '../src/messages.js'
import { pageLines, parseKeys, renderPage, runReader, textWidth } from '../src/reader/tui.js'
import { disguisePageLines, renderDisguise } from '../src/reader/disguise.js'
import { QIANZIWEN, makeEpub, tempDir } from './helpers.js'

const widthOf = text => [...text].reduce((w, ch) => w + cellWidth(ch.codePointAt(0)), 0)

function docOf(body) {
    installDom()
    return new DOMParser().parseFromString(
        `<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>x</title><style>p{}</style></head><body>${body}</body></html>`,
        'application/xhtml+xml')
}

const CHAPTERS = [
    ['第一章 起', Array.from({ length: 6 }, (_, i) => `<p>${i + 1}：${QIANZIWEN}${QIANZIWEN}</p>`).join('')],
    ['第二章 承', `<p>${QIANZIWEN}</p><h3 id="s1">小节</h3>` + Array.from({ length: 8 }, (_, i) => `<p>${i + 1}. ${QIANZIWEN.repeat(2)}</p>`).join('')],
    ['Chapter Three', Array.from({ length: 5 }, (_, i) => `<p>Paragraph ${i + 1}. The quick brown fox jumps over the lazy dog, and the reader wraps English at word boundaries.</p>`).join('')],
]
const TOC = [['第一章 起', 'text/0.xhtml'], ['第二章 承', 'text/1.xhtml'], ['小节', 'text/1.xhtml#s1'], ['Chapter Three', 'text/2.xhtml']]

async function sample(t) {
    const file = path.join(await tempDir(t), 'book.epub')
    await writeFile(file, await makeEpub(CHAPTERS, { toc: TOC }))
    return file
}

async function session(t, { width = 30, pageLines: lines = 5 } = {}) {
    const { book, CFI } = await openBook(await sample(t))
    const s = new ReadingSession({ book, CFI, width, pageLines: lines, imageLabel: '图片' })
    await s.open()
    return s
}

// --- Layout --------------------------------------------------------------------------------------

test('CJK text wraps by cell width, hangs closing punctuation and never starts a line with it', () => {
    const { lines } = layoutSection(docOf(`<p>${QIANZIWEN.repeat(3)}</p>`), { width: 21 })
    assert.ok(lines.length > 3)
    for (const line of lines) {
        assert.ok(widthOf(line.text) <= 23, line.text)
        if (widthOf(line.text) > 21) assert.match(line.text, /[，。]$/, 'only punctuation hangs')
    }
    for (const line of lines.slice(1)) assert.doesNotMatch(line.text, /^[，。]/)
    assert.equal(lines[0].text.slice(0, 4), '    ', 'CJK paragraphs indent two full-width cells')
    assert.equal(lines.map(l => l.text.trim()).join(''), QIANZIWEN.repeat(3))
})

test('English wraps at spaces and keeps words whole', () => {
    const text = 'The quick brown fox jumps over the lazy dog again and again.'
    const { lines } = layoutSection(docOf(`<p>${text}</p>`), { width: 16 })
    for (const line of lines) assert.ok(widthOf(line.text) <= 16, line.text)
    assert.equal(lines.map(l => l.text.trim()).join(' '), text)
})

test('whitespace, line breaks, lists, images and hidden content', () => {
    const { lines } = layoutSection(docOf(
        '<h2>第一章 起</h2><p>天地\n玄黄 宇宙</p><p>一<br/>二</p><ul><li>甲</li></ul>' +
        '<p><img src="a.png" alt="地图"/></p><script>bad()</script><p hidden="">secret</p><p style="display: none">no</p>'), { width: 40 })
    const texts = lines.map(l => [l.kind, l.text.trim()])
    assert.deepEqual(texts, [
        ['heading', '第一章 起'],
        ['blank', ''],
        ['text', '天地玄黄 宇宙'],
        ['text', '一'],
        ['text', '二'],
        ['text', '• 甲'],
        ['image', '[图片: 地图]'.replace('图片', 'Image')],
    ])
})

// --- Positions and paging ---------------------------------------------------------------------

test('a long <br>-separated paragraph of CJK and Latin keeps every character and its DOM point', () => {
    // Source line breaks join CJK characters, become spaces elsewhere; <br> is a line break.
    const unit = '天地玄黄\n宇宙洪荒，Hello\nworld 中文\nLatin 𠀀\n𠀁<br/>  dao\t\n道<br/>'
    const n = 3000
    const doc = docOf(`<p>${unit.repeat(n)}</p>`)
    const { paragraphs, lines } = layoutSection(doc, { width: 40 })
    assert.equal(paragraphs.length, 1)
    const p = paragraphs[0]
    const expected = '天地玄黄宇宙洪荒，Hello world 中文 Latin 𠀀𠀁\ndao 道\n'.repeat(n)
    assert.equal(p.text, expected)
    assert.equal(p.nodes.length, p.text.length)
    assert.equal(p.offsets.length, p.text.length)
    for (let i = 0; i < p.text.length; i++) {
        const node = p.nodes[i]
        if (node.nodeType === 3) {
            const source = node.data[p.offsets[i]]
            assert.ok(source === p.text[i] || (p.text[i] === ' ' && /\s/.test(source)), `character ${i}`)
        } else {
            assert.equal(p.text[i], '\n')
            assert.equal(node.childNodes[p.offsets[i]].localName, 'br')
        }
    }
    assert.equal(lines.filter(l => l.text.trim() === 'dao 道').length, n)
})

test('a line\'s CFI is the one foliate-js computes, and resolves back to the same line', async t => {
    const s = await session(t)
    await s.goToHref((await s.toc())[1].href)
    assert.equal(s.index, 1)
    assert.equal(await s.cfi(), 'epubcfi(/6/4!/4/2/1:0)', 'heading text of chapter two')
    let pages = 0
    do {
        const cfi = await s.cfi()
        const [index, top] = [s.index, s.top]
        await s.goToCfi(cfi)
        assert.deepEqual([s.index, s.top], [index, top], cfi)
        await s.goToCfi(cfi) // idempotent
        pages++
    } while (await s.next())
    assert.ok(pages > 5)
})

test('a position the app saved inside a paragraph opens on the line that shows it', async t => {
    const s = await session(t)
    // Chapter two: h2 /2, p /4, h3 /6, "1." /8, "2." /10; character 21 of its text.
    await s.open({ cfi: 'epubcfi(/6/4!/4/10/1:21)', fraction: 0.5 })
    assert.equal(s.index, 1)
    const { layout } = await s.section(1)
    const line = layout.lines[s.top]
    const para = layout.paragraphs[line.para]
    assert.ok(para.text.startsWith('2. '), para.text.slice(0, 5))
    assert.ok(line.start <= 21 && 21 < line.end, `${line.start}–${line.end}`)
})

test('paging shows every line exactly once, `pageLines` at a time, and back again', async t => {
    const s = await session(t, { pageLines: 4 })
    const all = []
    for (let i = 0; i < s.book.sections.length; i++) all.push(...(await s.section(i)).layout.lines.map(l => `${i}:${l.pos}:${l.text}`))
    const seen = []
    const fractions = []
    do {
        const page = await s.page()
        assert.ok(page.length >= 1 && page.length <= 4)
        seen.push(...page.map(l => `${s.index}:${l.pos}:${l.text}`))
        fractions.push(await s.fraction())
    } while (await s.next())
    assert.deepEqual(seen, all)
    assert.deepEqual(fractions, [...fractions].sort((a, b) => a - b), 'progress never goes back')
    assert.equal(fractions.at(-1), 1)
    // Backwards visits the same page starts.
    const backwards = []
    do backwards.push(`${s.index}:${s.top}`)
    while (await s.prev())
    assert.equal(backwards.at(-1), '0:0')
    assert.equal(new Set(backwards).size, backwards.length)
})

test('page size and width can change without losing the place', async t => {
    const s = await session(t, { width: 30, pageLines: 5 })
    await s.open({ cfi: 'epubcfi(/6/4!/4/10/1:21)' })
    s.setPageLines(12)
    assert.equal((await s.page()).length, 12)
    const first = (await s.page())[0]
    await s.setWidth(18)
    const { layout } = await s.section(s.index)
    const line = layout.lines[s.top]
    assert.equal(line.para, first.para)
    assert.ok(line.start <= first.start && first.start < line.end, 'the first character on screen stays on the first line')
})

test('the chapter shown follows the TOC, including entries inside a section', async t => {
    const s = await session(t)
    const toc = await s.toc()
    assert.deepEqual(toc.map(i => [i.label, i.index]), [['第一章 起', 0], ['第二章 承', 1], ['小节', 1], ['Chapter Three', 2]])
    for (const [i, item] of toc.entries()) {
        await s.goToHref(item.href)
        assert.equal(await s.currentTocIndex(), i, item.label)
    }
})

test('a fraction opens in the right section when there is no CFI', async t => {
    const s = await session(t)
    await s.open({ fraction: 0.99 })
    assert.equal(s.index, 2)
    await s.open({ fraction: 0.01 })
    assert.equal(s.index, 0)
})

test('FB2 books open and page', async t => {
    const file = path.join(await tempDir(t), 'b.fb2')
    await writeFile(file, `<?xml version="1.0" encoding="utf-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>FB</book-title><lang>zh</lang></title-info></description><body><section><title><p>第一章</p></title><p>${QIANZIWEN}</p></section><section><title><p>第二章</p></title><p>${QIANZIWEN}</p></section></body></FictionBook>`)
    const { book, CFI } = await openBook(file)
    const s = new ReadingSession({ book, CFI, width: 20, pageLines: 3 })
    await s.open()
    let pages = 1
    while (await s.next()) pages++
    assert.ok(pages >= 4)
    assert.match(await s.cfi(), /^epubcfi\(\/6\/4!/)
})

test('PDF and comics are refused', async t => {
    const dir = await tempDir(t)
    await writeFile(path.join(dir, 'a.pdf'), '%PDF-1.7 ...')
    await assert.rejects(openBook(path.join(dir, 'a.pdf')), e => e.code === 'UNSUPPORTED_FORMAT')
})

// --- Terminal UI ------------------------------------------------------------------------------

test('keys and escape sequences', () => {
    assert.deepEqual(parseKeys(' q\x1b[A\x1b[6~\x1bOB+-\r\x03\x1b'), ['space', 'q', 'up', 'pagedown', 'down', '+', '-', 'enter', 'ctrl-c', 'escape'])
})

test('screen geometry: lines per page from the setting, capped by the terminal', () => {
    assert.equal(pageLines(24, null), 22)
    assert.equal(pageLines(24, 10), 10)
    assert.equal(pageLines(24, 40), 22)
    assert.equal(textWidth(200, null), 80)
    assert.equal(textWidth(60, null), 56)
    assert.equal(textWidth(200, 120), 120)
    const strip = s => s.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, '')
    const short = renderPage({ title: 'T', chapter: 'C', lines: [{ text: 'a', kind: 'text' }, { text: 'b', kind: 'text' }], pageLines: 2, columns: 40, rows: 10, width: 30, footer: '50%' })
    assert.equal(short.length, 10)
    assert.deepEqual(short.slice(0, 5).map(strip).map(s => s.trim()), ['T · C', 'a', 'b', '', '50%'], 'footer right under a short page')
    const full = renderPage({ title: 'T', chapter: '', lines: Array.from({ length: 8 }, () => ({ text: 'x', kind: 'text' })), pageLines: 8, columns: 40, rows: 10, width: 30, footer: '50%' })
    assert.equal(strip(full.at(-1)).trim(), '50%')
})

function fakeTerminal({ columns = 50, rows = 14 } = {}) {
    const input = new EventEmitter()
    Object.assign(input, { isTTY: true, isRaw: false, setRawMode(v) { this.isRaw = v }, setEncoding() {}, pause() {}, resume() { this.emit('resumed') } })
    const output = new EventEmitter()
    const writes = []
    Object.assign(output, { isTTY: true, columns, rows, write: s => { writes.push(s) } })
    // Each key arrives on its own, as typed.
    const keys = list => input.once('resumed', () => {
        let i = 0
        const next = () => { if (i < list.length) { input.emit('data', list[i++]); setTimeout(next, 5) } }
        setImmediate(next)
    })
    return { input, output, writes, keys }
}

test('the reader changes lines per page with + and -, and reports the new setting', async t => {
    const s = await session(t)
    const term = fakeTerminal({ rows: 14 })
    term.keys(['-', '-', '-', ' ', '+', 'q'])
    const t9 = messages({ LANG: 'zh_CN.UTF-8' })
    const result = await runReader({ session: s, title: '样例书', settings: { lines: null, width: null }, t: t9.reader, input: term.input, output: term.output })
    assert.deepEqual(result, { moved: true, lines: 10 }, '12 → 9, then +1')
    assert.equal(s.pageLines, 10)
    const screen = term.writes.join('')
    assert.match(screen, /每页 9 行/)
    assert.match(screen, /\x1b\[\?1049h/, 'alternate screen on')
    assert.match(term.writes.at(-1), /\x1b\[\?1049l/, 'and off again')
    assert.equal(term.input.isRaw, false)
})

// --- Disguise ------------------------------------------------------------------------------

const SHELL = { user: 'me', host: 'devbox', cwd: '~/work/api' }
const plain = s => s.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, '')
const CJK = /[\u4e00-\u9fff]/

test('a disguised screen shows the page as command output, and hiding leaves only commands', () => {
    const page = Array.from({ length: 6 }, (_, i) => ({ text: `${i}${QIANZIWEN.slice(0, 24)}`, kind: 'text' }))
    const frame = hidden => renderDisguise({ page, first: 40, section: 3, columns: 72, rows: 20, percent: 45.6, hidden,
        shell: SHELL, now: new Date(2026, 11, 2, 14, 3), seed: 7 })
    const shown = frame(false)
    const hidden = frame(true)
    for (const screen of [shown, hidden]) {
        assert.equal(screen.lines.length, 20)
        for (const line of screen.lines) assert.ok(widthOf(plain(line)) <= 72, plain(line))
        assert.deepEqual(screen.cursor, { row: 20, col: 'me@devbox:~/work/api$ '.length + 1 })
        assert.match(plain(screen.lines.at(-1)), /^me@devbox:~\/work\/api\$ +45% 14:03$/)
    }
    const text = shown.lines.map(plain)
    const at = text.findIndex(l => l.includes("sed -n '41,46p'"))
    assert.equal(at, 20 - 1 - 7, 'the command right above the page, the page right above the prompt')
    assert.deepEqual(text.slice(at + 1, at + 7), page.map(l => l.text))
    assert.ok(!hidden.lines.some(l => CJK.test(l)), 'no trace of the book when hidden')
    assert.deepEqual(hidden.lines.slice(0, at), shown.lines.slice(0, at), 'the rest of the screen does not change')
    assert.deepEqual(frame(true), hidden, 'the same page draws the same screen')
})

test('disguise leaves room for fake output unless lines per page is set', () => {
    assert.equal(disguisePageLines(30, null), 18)
    assert.equal(disguisePageLines(14, null), 8)
    assert.equal(disguisePageLines(30, 25), 25)
    assert.equal(disguisePageLines(30, 99), 28)
    assert.equal(disguisePageLines(3, null), 1)
})

test('in disguise, q hides and shows the book, keys do nothing while hidden, Ctrl-C quits', async t => {
    const s = await session(t)
    const term = fakeTerminal({ rows: 14, columns: 60 })
    term.keys(['q', ' ', 'j', 'q', ' ', '\x03'])
    const t9 = messages({ LANG: 'zh_CN.UTF-8' })
    const result = await runReader({ session: s, title: '样例书', settings: { lines: null, width: null, disguise: true },
        t: t9.reader, input: term.input, output: term.output, shell: SHELL, seed: 3, now: () => new Date(2026, 11, 2, 9, 0) })
    const frames = term.writes.filter(w => w.includes('\x1b[H')).map(plain)
    assert.equal(frames.length, 6, 'the first screen, then one per key but Ctrl-C')
    assert.ok(!plain(term.writes.join('')).includes('样例书'), 'no title on screen')
    assert.ok(CJK.test(frames[0]))
    assert.ok(!CJK.test(frames[1]), 'q hides')
    assert.equal(frames[2], frames[1], 'space while hidden does nothing')
    assert.equal(frames[3], frames[1], 'j neither')
    assert.equal(frames[4], frames[0], 'q shows the same page again')
    assert.notEqual(frames[5], frames[4], 'space turns the page')
    assert.equal(s.pageLines, 8)
    assert.deepEqual(result, { moved: true, lines: null })
    assert.match(term.writes.at(-1), /\x1b\[\?1049l/)
})
