package com.zenread.reader.engine

import android.webkit.WebView
import com.zenread.core.model.Annotation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Commands into the page (functions `book.js` exposes on `window`). */
class ReaderController(private val webView: WebView) {
    fun nextPage() = call("nextPage()")
    fun prevPage() = call("prevPage()")
    fun nextSection() = call("nextSection()")
    fun prevSection() = call("prevSection()")
    /**
     * Page curl ([PageCurlFrame]): turns one page without animation and returns once the new page
     * is painted, or null when the page cannot (it is not ready, or an old bundle without
     * `zenTurnPage`).
     */
    suspend fun turnPageUnderCurl(direction: Int): PageCurlFrame.Turn? {
        val result = runCatching {
            evaluateAsync("return await window.zenTurnPage(${if (direction > 0) 1 else -1})", timeoutMs = 10_000)
        }.getOrNull() as? JsonObject ?: return null
        val moved = (result["moved"] as? JsonPrimitive)?.booleanOrNull ?: return null
        return PageCurlFrame.Turn(moved = moved, columns = result.int("columns") ?: 1)
    }

    fun goToHref(href: String) = call("goToHref(${JsonPrimitive(href)})")
    fun goToCfi(cfi: String) = call("goToCfi(${JsonPrimitive(cfi)})")
    fun goToPercent(fraction: Float) = call("goToPercent(${fraction.coerceIn(0f, 1f)})")
    fun changeStyle(style: JsonObject) = call("changeStyle($style)")

    fun clearSelection() = call("clearSelection()")

    /**
     * Replaces every drawn mark (highlights, underlines, bookmarks) with [annotations], then
     * reports the current page's bookmark as a `BookmarkState` event. foliate-js only reports
     * bookmarks on relocation, and the first relocation happens before marks are loaded.
     */
    fun replaceAnnotations(annotations: List<Annotation>) = call(
        """
        replaceReadingAnnotations(${JsonArray(annotations.map(::toJs))}).then(async () => {
          const cfi = reader.view.lastLocation?.cfi
          if (!cfi) return
          const { collapse, compare } = await import(location.origin + '/reader/src/epubcfi.js')
          const start = collapse(cfi), end = collapse(cfi, true)
          const mark = [...reader.annotationsByValue.values()].find(a => a.type === 'bookmark' &&
            compare(start, collapse(a.value)) <= 0 && compare(end, collapse(a.value)) > 0)
          window.flutter_inappwebview.callHandler('$BOOKMARK_STATE', { cfi: mark?.value ?? null })
        })
        """.trimIndent(),
    )

    /** Draws or redraws one mark; a mark on the same range is replaced. */
    fun showAnnotation(annotation: Annotation) = call("addAnnotation(${toJs(annotation)})")

    /** Removes the mark on [cfi]. For a bookmark, foliate-js answers with a `handleBookmark` remove. */
    fun hideAnnotation(cfi: String) = call("removeAnnotation(${JsonPrimitive(cfi)})")

    /** Asks foliate-js to bookmark the current page; it replies with a `BookmarkRequest`. */
    fun bookmarkCurrentPage() = call("addBookmarkHere()")

    /** PDF: back to the whole page after zooming in (foliate-js `zoomPdfView(1, reset)`). */
    fun resetPdfZoom() = call("window.zoomPdfReadingView?.(1, true)")

    /**
     * PDF: crops the pages to their content or shows them whole again, staying on the page. False
     * when the page could not change now (it is still loading, or this is not a PDF).
     */
    suspend fun setPdfTrimMargins(trim: Boolean): Boolean =
        (evaluateAsync("return await window.setPdfReadingLayout(${PdfReading.layout(trim)}, true)") as? JsonPrimitive)
            ?.booleanOrNull == true

    /**
     * Turns paragraph translation on or off (upstream `translateCurrentChapter`). foliate-js then
     * sends a [ReaderEvent.TranslateRequest] per visible paragraph, tagged with [generation].
     *
     * @param mode `off`, `bilingual` or `translation-only` (foliate-js `TranslationMode`).
     * @param textStyle `{color, italic, bold, size, font}` for translated paragraphs, or null.
     * @param clear drop translations already in the page (the service or language changed).
     * @param prefetchPages pages ahead to pre-translate, 0–5.
     */
    fun setTranslation(mode: String, generation: Long, textStyle: JsonObject?, clear: Boolean, prefetchPages: Int) = call(
        """
        (async () => {
          const view = reader.view
          if (!view?.setTranslationMode) return
          await view.setTranslationMode('off')
          if (${textStyle != null}) view.setTranslationTextStyle?.(${textStyle ?: "null"})
          if ($clear) view.clearTranslations?.()
          await view.setTranslationMode(${JsonPrimitive(mode)}, $generation)
          view.setTranslationPrefetchPages?.(${prefetchPages.coerceIn(0, 5)})
        })().catch(e => console.warn(e))
        """.trimIndent(),
    )

    /**
     * Text the reader has read up to the top of the visible page: the end of the previous
     * section (only when the current one has little before the page) and the current section up
     * to the page. Whitespace is collapsed. Null before the page is ready.
     */
    suspend fun textReadSoFar(): ReadSoFar? {
        val result = runCatching { evaluateAsync(READ_SO_FAR_SCRIPT, timeoutMs = 15_000) }.getOrNull() as? JsonObject
            ?: return null
        val previous = result.string("previous")
        val current = result.string("current")
        // Whole sections: collapse whitespace off the main thread.
        return withContext(Dispatchers.Default) {
            val norm = { s: String? -> s.orEmpty().replace(WHITESPACE, " ").trim() }
            ReadSoFar(previous = norm(previous), current = norm(current))
                .takeIf { it.previous.isNotEmpty() || it.current.isNotEmpty() }
        }
    }

    /** See [textReadSoFar]. */
    data class ReadSoFar(val previous: String, val current: String)

    // --- In-book search ------------------------------------------------------------------------

    /**
     * Searches the whole book for [query] (case- and diacritic-insensitive), drawing every hit
     * in the page and reporting them as [ReaderEvent.SearchHits] tagged with [requestId].
     * Returns when the search finished, failed or was replaced by a newer one.
     */
    suspend fun search(query: String, requestId: Long) {
        val options = buildJsonObject {
            put("scope", "book")
            put("matchCase", false)
            put("matchDiacritics", false)
            put("matchWholeWords", false)
            put("requestId", requestId)
        }
        evaluateAsync("await window.search(${JsonPrimitive(query)}, $options); return true", SEARCH_TIMEOUT_MS)
    }

    /** Stops a running search and removes the drawn hits. */
    fun clearSearch() = call("window.clearSearch()")

    // --- Images --------------------------------------------------------------------------------

    /**
     * Images in the whole book for the gallery opened by the [ReaderEvent.ImageClick] with
     * [token]: their count and the position of the tapped one, or null when that gallery is gone.
     * Parses every section, so it can take a while on big books.
     */
    suspend fun imageGallery(token: Long): ImageGallery? {
        val index = evaluateAsync("return await window.bookImageGalleryIndex($token) ?? null") as? JsonObject
            ?: return null
        val count = index.int("count") ?: return null
        val initial = index.int("initialIndex") ?: return null
        return ImageGallery(count, initial).takeIf { count > 0 && initial in 0 until count }
    }

    /** Image [index] of the gallery with [token] as a `data:` URL, or null when unavailable. */
    suspend fun galleryImage(token: Long, index: Int): String? =
        (evaluateAsync("return await window.bookImageGalleryImage($token, $index) ?? null") as? JsonPrimitive)
            ?.takeIf { it.isString && it.content.startsWith("data:image/") }?.content

    fun closeImageGallery(token: Long) = call("window.closeBookImageGallery($token)")

    data class ImageGallery(val count: Int, val initialIndex: Int)

    /**
     * Plain text of the chapter on screen (whitespace collapsed), or null before the page is
     * ready. Call on the main thread.
     */
    suspend fun chapterText(): String? {
        val raw = suspendCancellableCoroutine<String?> { cont ->
            webView.evaluateJavascript(CHAPTER_TEXT_SCRIPT) { cont.resume(it) }
        } ?: return null
        // A chapter can be hundreds of KB: decode and normalise it off the main thread.
        return withContext(Dispatchers.Default) {
            val text = runCatching { Json.parseToJsonElement(raw).jsonPrimitive.contentOrNull }.getOrNull()
            text?.replace(SPACES, " ")
                ?.replace(BLANK_LINES, "\n\n")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }

    private fun call(script: String) {
        // Before onLoadEnd `reader` is undefined; swallow instead of surfacing JS errors.
        webView.evaluateJavascript("try { $script } catch (e) { console.warn(e) }", null)
    }

    // --- Async evaluation (phase 3) ------------------------------------------------------------

    /**
     * Runs [body] as the body of an async JS function and returns its (JSON) result.
     * `evaluateJavascript` cannot await promises, so the result comes back through the bridge
     * as an [ASYNC_RESULT] call, which [ReaderBridge] routes to [deliverAsyncResult].
     * Throws [ScriptException] when the script throws or no answer arrives within [timeoutMs].
     */
    suspend fun evaluateAsync(body: String, timeoutMs: Long = 35_000): JsonElement? {
        val id = asyncIds.incrementAndGet()
        val result = CompletableDeferred<JsonElement?>()
        asyncResults[id] = result
        val script = """
            (async () => { $body })().then(
              v => window.flutter_inappwebview.callHandler('$ASYNC_RESULT', $id, v === undefined ? null : v),
              e => window.flutter_inappwebview.callHandler('$ASYNC_RESULT', $id, null, String(e && e.message || e)))
        """.trimIndent()
        try {
            webView.evaluateJavascript(script, null)
            return withTimeoutOrNull(timeoutMs) { result.await() }
                ?: if (result.isCompleted) null else throw ScriptException("Timed out")
        } finally {
            asyncResults.remove(id)
        }
    }

    class ScriptException(message: String) : Exception(message)

    // --- Read aloud (phase 3) ------------------------------------------------------------------

    /**
     * Starts the speech cursor at [fromCfi] or at the visible page, highlighting the first
     * sentence. [paragraphMode] groups sentences into passages of up to [maxCharacters].
     */
    suspend fun ttsStart(fromCfi: String?, paragraphMode: Boolean, maxCharacters: Int = 240): TtsDetail? = parseTtsDetail(
        evaluateAsync(
            """
            window.ttsSetParagraphMode($paragraphMode, $maxCharacters)
            const text = ${if (fromCfi != null) "await window.ttsFromCfi(${JsonPrimitive(fromCfi)}, false)" else "await window.ttsHere()"}
            $TTS_DETAIL
            """.trimIndent(),
        ),
    )

    /** Advances the speech cursor (crossing chapters) and highlights the new sentence. */
    suspend fun ttsNext(): TtsDetail? = parseTtsDetail(evaluateAsync("const text = await window.ttsNext()\n$TTS_DETAIL"))

    suspend fun ttsPrev(): TtsDetail? = parseTtsDetail(evaluateAsync("const text = await window.ttsPrev()\n$TTS_DETAIL"))

    /** The current sentence and the next ones (across loaded chapters) without moving the cursor. */
    suspend fun ttsCollect(count: Int): List<TtsDetail> =
        (evaluateAsync("return window.ttsCollectDetails($count, true, 1)") as? JsonArray)
            ?.mapNotNull { parseTtsDetail(it) }.orEmpty()

    /** Moves the in-sentence highlight/page to the spoken position. */
    fun ttsFollowProgress(cfi: String?, text: String, offset: Int?, fraction: Float?) = call(
        "window.ttsFollowProgress?.(${
            buildJsonObject {
                cfi?.let { put("cfi", it) }
                put("text", text)
                offset?.let { put("offset", it) }
                fraction?.let { put("fraction", it) }
            }
        })",
    )

    /** While true the page stops drawing the highlight and turning pages (app in background). */
    fun ttsSetBackground(background: Boolean) = call("window.ttsSetBackground?.($background)")

    /** Drops the speech cursor and its highlight. */
    fun ttsStop() = call("window.ttsStop?.()")

    /**
     * Keeps the renderer process at the app's priority while hidden, so the system does not
     * reclaim it while read-aloud is driving it with the screen off.
     */
    fun keepRendererAlive(enabled: Boolean) {
        if (enabled) {
            if (savedRendererPolicy == null) {
                savedRendererPolicy = webView.rendererRequestedPriority to webView.rendererPriorityWaivedWhenNotVisible
            }
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        } else {
            val (priority, waived) = savedRendererPolicy ?: return
            savedRendererPolicy = null
            webView.setRendererPriorityPolicy(priority, waived)
        }
    }

    private var savedRendererPolicy: Pair<Int, Boolean>? = null

    // --- Auto reading --------------------------------------------------------------------------

    /**
     * Scrolls the page by itself at [speed] times the pace foliate-js works out from the text on
     * screen, or changes the speed when it already does. False when it cannot right now: the page
     * is not scrolled, still loading, or has a selection or footnote open. When it ends, a
     * [ReaderEvent.AutoScrollStopped] carries [session].
     */
    suspend fun setAutoScroll(speed: Float, session: Long): Boolean = try {
        val started = evaluateAsync(
            "return window.setReaderAutoScroll({ enabled: true, speed: $speed, session: $session }) === true",
            timeoutMs = 5_000,
        )
        (started as? JsonPrimitive)?.booleanOrNull == true
    } catch (_: ScriptException) {
        false
    }

    fun stopAutoScroll() = call("window.stopReaderAutoScroll?.('manual')")

    /** A speech unit reported by foliate-js. */
    data class TtsDetail(val text: String, val cfi: String?, val section: Int?)

    internal companion object {
        private val WHITESPACE = Regex("\\s+")
        private val SPACES = Regex("[ \\t\\u00A0]+")
        private val BLANK_LINES = Regex("\\s*\\n\\s*(\\n\\s*)+")

        /**
         * Text of the displayed section with one line per block element. `theChapterContent()`
         * (plain `textContent`) glues headings to the following paragraph; it stays the fallback.
         */
        const val CHAPTER_TEXT_SCRIPT = """(function () {
  try {
    const doc = reader.view.renderer.getContents?.()?.[0]?.doc
    const body = doc && doc.body
    if (!body) return theChapterContent()
    const BLOCK = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd,td,th,figcaption,div,section,article,aside'
    const norm = s => (s || '').replace(/\s+/g, ' ').trim()
    const all = norm(body.textContent)
    const lines = []
    let covered = 0
    for (const el of body.querySelectorAll(BLOCK)) {
      if (el.querySelector(BLOCK)) continue
      const t = norm(el.textContent)
      if (t) { lines.push(t); covered += t.length }
    }
    return covered >= all.length * 0.5 ? lines.join('\n\n') : all
  } catch (e) {
    try { return theChapterContent() } catch (e2) { return null }
  }
})()"""

        /** Body of [textReadSoFar]'s async function. */
        const val READ_SO_FAR_SCRIPT = """
            const view = reader.view
            const index = reader.index
            const entry = (view.renderer.getContents?.() ?? []).find(c => c.index === index)
            const doc = entry?.doc
            let current = ''
            if (doc?.body) {
              const range = view.lastLocation?.range
              if (range && range.startContainer?.ownerDocument === doc) {
                const before = doc.createRange()
                before.setStart(doc.body, 0)
                before.setEnd(range.startContainer, range.startOffset)
                current = before.toString()
              } else {
                current = doc.body.textContent ?? ''
              }
            }
            let previous = ''
            if (current.length < 6000 && index > 0) {
              const prevDoc = await view.book.sections[index - 1]?.createDocument?.()
              previous = prevDoc?.body?.textContent ?? ''
            }
            return { previous, current }
        """

        /** A whole-book search walks every section; give big books time. */
        const val SEARCH_TIMEOUT_MS = 10 * 60_000L

        /** Host-only handler name; not part of upstream foliate-js. */
        const val BOOKMARK_STATE = "zenBookmarkState"

        /** Host-only handler carrying [evaluateAsync] results: `(id, value, error?)`. */
        const val ASYNC_RESULT = "zenAsyncResult"

        private val asyncIds = AtomicInteger()
        private val asyncResults = ConcurrentHashMap<Int, CompletableDeferred<JsonElement?>>()

        /** Called by [ReaderBridge] on the main thread. */
        fun deliverAsyncResult(args: JsonArray) {
            val id = (args.getOrNull(0) as? JsonPrimitive)?.intOrNull ?: return
            val result = asyncResults[id] ?: return
            val error = (args.getOrNull(2) as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (error != null) {
                result.completeExceptionally(ScriptException(error))
            } else {
                result.complete(args.getOrNull(1)?.takeUnless { it is JsonNull })
            }
        }

        /** Result of a cursor move: `text` (empty at the end of the book) plus cfi and section. */
        private const val TTS_DETAIL = """
            if (!text || !String(text).trim()) return null
            const detail = window.ttsCurrentDetail() ?? {}
            return { text: String(text), cfi: detail.cfi ?? null, section: reader.view.tts?.sectionIndex ?? null }
        """

        fun parseTtsDetail(element: JsonElement?): TtsDetail? {
            val detail = element as? JsonObject ?: return null
            val text = detail.string("text")?.takeIf { it.isNotBlank() } ?: return null
            return TtsDetail(text = text, cfi = detail.string("cfi"), section = detail.int("section"))
        }

        /** The shape `book.js` expects (see upstream `BookNote.toJson`). */
        fun toJs(annotation: Annotation): JsonObject = buildJsonObject {
            put("id", annotation.id)
            put("value", annotation.cfi)
            put("type", annotation.type.jsName)
            put("color", "#${annotation.color}")
            put("note", annotation.text)
            put("hasReaderNote", annotation.hasNote)
        }
    }
}
