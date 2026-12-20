package com.zenread.data.ai.rag

import com.zenread.core.model.BookFormat
import com.zenread.reader.engine.HeadlessBook
import com.zenread.reader.engine.HeadlessBookException
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** A paragraph-like block of text and the CFI of its start. */
data class TextBlock(val text: String, val cfi: String)

/** One spine section (EPUB chapter file, PDF page…) with the TOC title that covers it. */
data class ExtractedSection(val index: Int, val title: String, val blocks: List<TextBlock>)

class BookExtractionException(message: String) : Exception(message)

/**
 * Extracts the text of a whole book with foliate-js in an offscreen WebView ([HeadlessBook]),
 * section by section, keeping a CFI per block so retrieved passages can jump back into the reader.
 * CFIs are computed exactly like foliate-js search results (`view.getCFI(index, range)`
 * on `section.createDocument()`), so they resolve in the normal reader.
 *
 * Ported in spirit from upstream `BookContentSearchRepository.extractChaptersForIndex`
 * (Modu / ReadAny, GPL-3.0), which also drives a headless reader page.
 */
@Singleton
class BookTextExtractor @Inject constructor(
    private val headless: HeadlessBook,
) {
    /**
     * Calls [onSection] for every section in spine order; [onProgress] gets (done, total).
     * [sections] limits extraction to those spine indexes (out-of-range ones are ignored); then
     * `total` is the number of sections extracted. [onMeta] gets the book's section count first.
     * Must not run concurrently with itself for the same book (the caller serialises).
     */
    suspend fun extract(
        file: File,
        format: BookFormat,
        onProgress: suspend (done: Int, total: Int) -> Unit,
        onSection: suspend (ExtractedSection) -> Unit,
        sections: Collection<Int>? = null,
        onMeta: suspend (sectionCount: Int) -> Unit = {},
    ) {
        try {
            headless.open(file, format, RESULT_HANDLER) {
                evaluate(HELPERS)
                val meta = call("meta", "zenIndexMeta('meta')", SECTION_TIMEOUT_MS)
                val titles = (meta["titles"] as? JsonArray).orEmpty().map { it.jsonPrimitive.contentOrNull.orEmpty() }
                val total = meta["count"]?.jsonPrimitive?.intOrNull ?: 0
                if (total == 0) throw BookExtractionException("No readable sections were found")
                val sectionOnly = format == BookFormat.PDF || format == BookFormat.CBZ
                onMeta(total)
                val wanted = sections?.filter { it in 0 until total }?.distinct()?.sorted() ?: (0 until total).toList()
                onProgress(0, wanted.size)
                for ((done, index) in wanted.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val result = call("s$index", "zenIndexSection('s$index', $index, $sectionOnly)", SECTION_TIMEOUT_MS)
                    val sectionCfi = result["sectionCfi"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val blocks = (result["blocks"] as? JsonArray).orEmpty().mapNotNull { item ->
                        val obj = item as? JsonObject ?: return@mapNotNull null
                        val text = obj["t"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (text.isEmpty()) return@mapNotNull null
                        val cfi = obj["c"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: sectionCfi
                        TextBlock(text, cfi)
                    }
                    if (blocks.isNotEmpty()) onSection(ExtractedSection(index, titles.getOrNull(index).orEmpty(), blocks))
                    onProgress(done + 1, wanted.size)
                }
            }
        } catch (e: HeadlessBookException) {
            throw BookExtractionException(e.message.orEmpty())
        }
    }

    private companion object {
        const val RESULT_HANDLER = "zenIndexResult"
        const val SECTION_TIMEOUT_MS = 60_000L

        /**
         * Host-only helpers (not part of upstream foliate-js). Results return through the
         * bridge because `evaluateJavascript` cannot await promises.
         */
        val HELPERS = """
            (function () {
              const send = (key, data) => window.flutter_inappwebview.callHandler('$RESULT_HANDLER', Object.assign({ key }, data))
              const norm = s => (s || '').replace(/\s+/g, ' ').trim()
              window.zenIndexMeta = async key => {
                const view = reader.view, book = view.book, count = (book.sections || []).length
                const titles = new Array(count).fill(null)
                const visit = async items => {
                  for (const item of items || []) {
                    try {
                      const r = await view.resolveNavigation(item.href)
                      if (r && r.index != null && titles[r.index] == null) titles[r.index] = norm(item.label)
                    } catch (e) {}
                    await visit(item.subitems)
                  }
                }
                try { await visit(book.toc) } catch (e) {}
                let last = ''
                await send(key, { count, titles: titles.map(t => (last = t || last)) })
                return true
              }
              const BLOCK = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd,td,th,figcaption,div,section,article,aside'
              window.zenIndexSection = async (key, index, sectionOnly) => {
                const view = reader.view, section = view.book.sections[index]
                const out = { blocks: [], sectionCfi: '' }
                try {
                  out.sectionCfi = view.getCFI(index)
                  if (!section || !section.createDocument || section.linear === 'no') return send(key, out)
                  const doc = await section.createDocument()
                  const body = doc && doc.body
                  if (!body) return send(key, out)
                  const bodyText = norm(body.textContent)
                  if (!sectionOnly) {
                    let covered = 0
                    for (const el of body.querySelectorAll(BLOCK)) {
                      if (el.querySelector(BLOCK)) continue
                      const t = norm(el.textContent)
                      if (!t) continue
                      let c = null
                      try {
                        const range = doc.createRange()
                        range.selectNodeContents(el)
                        range.collapse(true)
                        c = view.getCFI(index, range)
                      } catch (e) {}
                      out.blocks.push({ t, c })
                      covered += t.length
                    }
                    // Text outside leaf blocks (bare <body> text, odd markup): keep it whole.
                    if (covered < bodyText.length * 0.5) out.blocks = []
                  }
                  if (!out.blocks.length && bodyText) out.blocks = [{ t: bodyText, c: null }]
                } catch (e) {
                  console.warn('zenIndexSection', index, e)
                }
                return send(key, out)
              }
              return true
            })()
        """.trimIndent()
    }
}
