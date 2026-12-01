package com.zenread.feature.reader.lookup

import com.zenread.data.ai.lookup.Occurrence
import com.zenread.data.ai.lookup.SpoilerGuard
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

    /** Text of every section up to [boundary], the last one cut at it. */
    suspend fun textBefore(boundary: String): List<String>?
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

    override suspend fun textBefore(boundary: String): List<String>? =
        (eval(LookupScripts.textBefore(boundary), timeoutMs = SCAN_TIMEOUT_MS) as? JsonArray)
            ?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }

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
            // Stop at the first hit that does not end before the boundary.
            if (stop && stop.compareBoundaryPoints(Range.END_TO_START, range) < 0) break
            const cfi = view.getCFI(index, range)
            if (CFI.compare(cfi, boundary) >= 0) break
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
            const hit = { cfi, chapter: chapters[index]?.title ?? '', pre: excerpt.pre, match: excerpt.match, post }
            if (head.length < $HEAD) head.push(hit)
            else { tail.push(hit); if (tail.length > $TAIL) tail.shift() }
          }
        }
        return { count, hits: head.concat(tail) }
    """.trimIndent()

    fun textBefore(boundary: String) = """
        $IMPORTS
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
        return out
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
