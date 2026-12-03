package com.zenread.feature.reader.lookup

import com.zenread.data.ai.lookup.Occurrence
import com.zenread.data.ai.lookup.SpoilerGuard
import com.zenread.data.ai.lookup.TextSampler
import com.zenread.feature.reader.lookup.LookupScripts.text
import com.zenread.feature.reader.ai.recapText
import com.zenread.reader.engine.ReaderController
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The selection's paragraph around the selected text. */
data class Paragraph(val before: String, val after: String)

/** Earlier occurrences of a term: up to a few of the first and the latest, plus the total. */
data class Occurrences(val count: Int, val hits: List<Occurrence>)

/** Book text the lookup needs, read from the live page. Every method stops at a boundary CFI. */
interface LookupPage {
    suspend fun paragraph(selectionCfi: String): Paragraph?

    /** Earlier matches of [query] that end before [boundary]. */
    suspend fun occurrences(query: String, boundary: String): Occurrences?

    /** The most recent text read before the visible page. */
    suspend fun recentText(): String?

    /**
     * Text of every section up to [boundary], the last one cut at it, sampled into [budget]
     * characters as [com.zenread.data.ai.lookup.TextSampler.sample] does.
     */
    suspend fun sampledTextBefore(boundary: String, budget: Int): String?
}

/** [LookupPage] over foliate-js through [ReaderController.evaluateAsync]. Call on the main thread. */
internal class ControllerLookupPage(private val controller: () -> ReaderController?) : LookupPage {
    override suspend fun paragraph(selectionCfi: String): Paragraph? {
        val result = eval(LookupScripts.paragraph(selectionCfi), timeoutMs = 10_000) as? JsonObject ?: return null
        return Paragraph(result.text("before"), result.text("after"))
    }

    override suspend fun occurrences(query: String, boundary: String): Occurrences? =
        LookupScripts.parseOccurrences(eval(LookupScripts.occurrences(query, boundary), timeoutMs = SCAN_TIMEOUT_MS), boundary)

    override suspend fun recentText(): String? = controller()?.textReadSoFar()?.let(::recapText)

    override suspend fun sampledTextBefore(boundary: String, budget: Int): String? =
        (eval(LookupScripts.sampledTextBefore(boundary, budget), timeoutMs = SCAN_TIMEOUT_MS) as? JsonPrimitive)
            ?.contentOrNull

    private suspend fun eval(script: String, timeoutMs: Long): JsonElement? {
        val page = controller() ?: return null
        return runCatching { page.evaluateAsync(script, timeoutMs) }.getOrNull()
    }

    private companion object {
        /** Both scans walk every section up to the position; give long books time. */
        const val SCAN_TIMEOUT_MS = 120_000L
    }
}

/** Page scripts (bodies for [ReaderController.evaluateAsync]) and their result parsing. */
internal object LookupScripts {
    /** First and latest occurrences kept by the page scan. */
    const val HEAD = 3
    const val TAIL = 27

    /** Characters kept per section for the glossary (start and end). */
    const val SECTION_CAP = 60_000

    private const val IMPORTS = """
        const view = reader.view
        const book = view.book
        const CFI = await import(location.origin + '/reader/src/epubcfi.js')
        const clean = s => String(s ?? '').replace(/\s+/g, ' ')
        // The boundary as a Range in this section's document; null when the boundary is the
        // section start (nothing in the section is before it).
        const stopIn = (doc, target) => {
          const frag = target.anchor?.(doc)
          // Duck-typed on purpose: a rendered section lives in an iframe, whose Range is a
          // different constructor from this window's, so an instanceof check fails there.
          if (frag && typeof frag.compareBoundaryPoints === 'function') return frag
          if (frag && frag.nodeType) { const r = doc.createRange(); r.selectNode(frag); return r }
          return null
        }
    """

    fun paragraph(selectionCfi: String) = """
        $IMPORTS
        const target = await view.resolveCFI(${js(selectionCfi)})
        if (!target || target.index == null) return null
        const entry = (view.renderer.getContents?.() ?? []).find(c => c.index === target.index)
        const doc = entry?.doc ?? await book.sections[target.index].createDocument()
        const range = stopIn(doc, target)
        if (!range) return null
        const BLOCK = /^(P|LI|BLOCKQUOTE|H[1-6]|DD|DT|TD|PRE|FIGCAPTION|DIV|SECTION|ARTICLE|BODY)$/
        let block = range.startContainer
        while (block && !(block.nodeType === 1 && BLOCK.test(String(block.nodeName).toUpperCase()))) block = block.parentNode
        if (!block) return null
        const before = doc.createRange()
        before.setStart(block, 0)
        before.setEnd(range.startContainer, range.startOffset)
        const after = doc.createRange()
        after.setStart(range.endContainer, range.endOffset)
        after.setEnd(block, block.childNodes.length)
        return { before: clean(before.toString()).slice(-1500), after: clean(after.toString()).slice(0, 200) }
    """.trimIndent()

    fun occurrences(query: String, boundary: String) = """
        $IMPORTS
        const { searchMatcher } = await import(location.origin + '/reader/src/search.js')
        const { textWalker } = await import(location.origin + '/reader/src/text-walker.js')
        const boundary = ${js(boundary)}
        const target = await view.resolveCFI(boundary)
        if (!target || target.index == null) return null
        const matcher = searchMatcher(textWalker, {
          defaultLocale: view.language?.canonical, matchCase: false, matchDiacritics: false, matchWholeWords: false })
        const chapters = view.getProgressChapters?.() ?? []
        const head = [], tail = []
        let count = 0
        for (let index = 0; index <= target.index; index++) {
          const section = book.sections[index]
          if (!section?.createDocument) continue
          const doc = await section.createDocument()
          let stop = null
          if (index === target.index) {
            stop = stopIn(doc, target)
            if (!stop) break
          }
          for (const { range, excerpt } of matcher(doc, ${js(query)})) {
            // Stop at the first hit that does not end before the boundary. Only the boundary's
            // section can reach it: earlier sections need no CFI until a hit is kept.
            let cfi = null
            if (stop) {
              if (stop.compareBoundaryPoints(Range.END_TO_START, range) < 0) break
              cfi = view.getCFI(index, range)
              if (CFI.compare(cfi, boundary) >= 0) break
            }
            let post = excerpt.post
            if (stop) {
              // Never quote text past the boundary.
              const gap = doc.createRange()
              gap.setStart(range.endContainer, range.endOffset)
              gap.setEnd(stop.startContainer, stop.startOffset)
              const room = clean(gap.toString()).length
              if (room < post.length) post = post.slice(0, room)
            }
            count++
            const hit = { index, range, cfi, chapter: chapters[index]?.title ?? '', pre: excerpt.pre, match: excerpt.match, post }
            if (head.length < $HEAD) head.push(hit)
            else { tail.push(hit); if (tail.length > $TAIL) tail.shift() }
          }
        }
        const hits = head.concat(tail).map(({ index, range, cfi, ...hit }) =>
          ({ cfi: cfi ?? view.getCFI(index, range), ...hit }))
        return { count, hits }
    """.trimIndent()

    /**
     * The text of every section up to [boundary] (the last one cut at it), each cut to
     * [SECTION_CAP] (start and end), fitted into [budget] characters in the page itself with
     * [SAMPLE] (the same result as [TextSampler.sample] on those sections), so only the sample
     * crosses into the app.
     */
    fun sampledTextBefore(boundary: String, budget: Int) = """
        $IMPORTS
        $SAMPLE
        const target = await view.resolveCFI(${js(boundary)})
        if (!target || target.index == null) return null
        const out = []
        for (let index = 0; index <= target.index; index++) {
          const section = book.sections[index]
          if (!section?.createDocument) continue
          const doc = await section.createDocument()
          if (!doc?.body) continue
          let text = ''
          if (index === target.index) {
            const stop = stopIn(doc, target)
            if (!stop) break
            const before = doc.createRange()
            before.setStart(doc.body, 0)
            before.setEnd(stop.startContainer, stop.startOffset)
            text = before.toString()
          } else {
            text = doc.body.textContent ?? ''
          }
          text = clean(text).trim()
          const cap = $SECTION_CAP
          if (text.length > cap) text = text.slice(0, cap / 2) + ' … ' + text.slice(-cap / 2)
          out.push(text)
        }
        return sample(out, $budget)
    """.trimIndent()

    /**
     * [TextSampler.sample] and [TextSampler.windows] in JavaScript, step for step (integer
     * division and `toInt()` as `Math.trunc`), so the page returns the same sample.
     */
    internal val SAMPLE = """
        const GAP = ${js(TextSampler.GAP)}
        const windows = (text, share) => {
          if (text.length <= share) return text
          const count = Math.max(1, Math.trunc(share / ${TextSampler.WINDOW}))
          const size = Math.trunc(share / count)
          if (count === 1) return text.slice(text.length - size)
          const stride = (text.length - size) / (count - 1)
          const parts = []
          for (let k = 0; k < count; k++) {
            const start = Math.min(Math.max(Math.trunc(k * stride), 0), text.length - size)
            parts.push(text.substring(start, start + size))
          }
          return parts.join(GAP)
        }
        const sample = (sections, budget) => {
          const texts = sections.map(t => t.trim()).filter(t => t.length > 0)
          if (texts.length === 0 || budget <= 0) return ''
          const total = texts.reduce((a, t) => a + t.length, 0)
          if (total + (texts.length - 1) * GAP.length <= budget) return texts.join(GAP)
          const weights = texts.map((t, i) => i === texts.length - 1 ? t.length * 2 : t.length)
          const weightSum = weights.reduce((a, b) => a + b, 0)
          const usable = Math.max(budget - texts.length * GAP.length, texts.length)
          let out = ''
          texts.forEach((text, i) => {
            const share = Math.min(Math.max(${TextSampler.MIN_SHARE}, Math.trunc(usable * (weights[i] / weightSum))), text.length)
            if (out.length > 0) out += GAP
            out += windows(text, share)
          })
          return out.length > budget ? out.slice(out.length - budget) : out
        }
    """.trimIndent()

    /** Parses the scan result, then filters it again in Kotlin with [SpoilerGuard]. */
    fun parseOccurrences(element: JsonElement?, boundary: String): Occurrences? {
        val result = element as? JsonObject ?: return null
        val hits = (result["hits"] as? JsonArray).orEmpty().mapNotNull { item ->
            val hit = item as? JsonObject ?: return@mapNotNull null
            val cfi = hit.text("cfi").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Occurrence(cfi, hit.text("chapter").trim(), hit.text("pre"), hit.text("match"), hit.text("post"))
        }
        val safe = SpoilerGuard.before(hits, boundary) { it.cfi }
        val count = ((result["count"] as? JsonPrimitive)?.intOrNull ?: hits.size) - (hits.size - safe.size)
        return Occurrences(count.coerceAtLeast(safe.size), safe)
    }

    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun js(value: String) = JsonPrimitive(value).toString()
}
