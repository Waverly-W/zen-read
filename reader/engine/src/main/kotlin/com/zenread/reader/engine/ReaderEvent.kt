package com.zenread.reader.engine

import com.zenread.core.model.AnnotationType
import com.zenread.core.model.TocItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Events foliate-js sends through `callHandler`. Unhandled names map to null. */
sealed interface ReaderEvent {
    /**
     * The book is open. [rightToLeft]: its pages turn right to left (`book.dir`), e.g. a CBZ
     * whose ComicInfo.xml marks it as manga read right to left.
     */
    data class LoadEnd(val rightToLeft: Boolean = false) : ReaderEvent
    data class LoadError(val name: String) : ReaderEvent

    data class Relocated(
        val cfi: String,
        val fraction: Float,
        val chapterTitle: String?,
        val chapterHref: String?,
        val chapterPage: Int,
        val chapterPages: Int,
        /** 1-based section (spine item) index; for PDF and CBZ, a section is one page. */
        val section: Int,
        val sections: Int,
        /** True for real moves (page turns, jumps, user scrolling); false for re-layouts. */
        val userAction: Boolean,
        /** CFI of the bookmark on this page, or null when the page has none. */
        val bookmarkCfi: String? = null,
        /** PDF only: the page's zoom (1 = whole page), from foliate-js `pdfRegion`; null otherwise. */
        val pdfZoom: Float? = null,
        /** Pages side by side on screen (text columns, a two-page spread). */
        val columns: Int = 1,
    ) : ReaderEvent

    /**
     * Page curl: a swipe foliate-js recognised asks the host to turn ([direction] 1 forward,
     * -1 back), so it can draw the curl ([PageCurlFrame.turn]).
     */
    data class PageTurnRequest(val direction: Int) : ReaderEvent

    data class TocLoaded(val items: List<TocItem>) : ReaderEvent

    /** Tap in page coordinates normalized to 0..1. */
    data class Tap(val x: Float, val y: Float) : ReaderEvent

    /** The user finished selecting text. [annotationIds] are marks the selection overlaps. */
    data class SelectionEnd(
        val cfi: String,
        val text: String,
        val rect: PageRect,
        val annotationIds: List<Long>,
    ) : ReaderEvent

    data object SelectionCleared : ReaderEvent

    /** The user tapped an existing highlight or underline. */
    data class AnnotationTap(val id: Long, val cfi: String, val rect: PageRect) : ReaderEvent

    /**
     * foliate-js asks the host to add or remove a bookmark (after `addBookmarkHere()`,
     * the pull-down gesture, or removing the page's bookmark).
     */
    data class BookmarkRequest(
        val remove: Boolean,
        val cfi: String,
        val excerpt: String,
        val fraction: Float,
    ) : ReaderEvent

    /** The page is ready for annotations; reply with `replaceAnnotations`. */
    data object AnnotationsWanted : ReaderEvent

    /** Bookmark on the current page after marks were (re)loaded; null when there is none. */
    data class BookmarkState(val cfi: String?) : ReaderEvent

    /**
     * foliate-js `translator.js` asks for the translation of one paragraph (upstream
     * `translateText` handler). The host answers through the bridge's return value: the
     * translated string, or null to skip the paragraph. Never sent unless the host turned
     * translation on with [ReaderController.setTranslation].
     *
     * @param generation the session id passed to `setTranslationMode`; stale ids must get null.
     * @param prefetchPages > 0 for speculative requests for pages ahead.
     */
    data class TranslateRequest(val text: String, val generation: Long?, val prefetchPages: Int) : ReaderEvent
    /** Read aloud (phase 3): the speech cursor entered the chapter [chapterTitle]. */
    data class TtsChapter(val chapterTitle: String) : ReaderEvent

    /**
     * Read aloud (phase 3): position of the sentence being spoken. Sent even while the page is
     * hidden, so progress can be saved when the screen is off.
     */
    data class TtsProgress(val cfi: String, val fraction: Float) : ReaderEvent

    /**
     * In-book search (`window.search`, started by [ReaderController.search]): hits in one
     * chapter. Events of an older [requestId] are stale and must be dropped.
     */
    data class SearchHits(val requestId: Long, val chapter: String, val hits: List<SearchHit>) : ReaderEvent

    /** In-book search: share of sections searched so far. Reaches 1 before the last hits arrive. */
    data class SearchProgress(val requestId: Long, val fraction: Float) : ReaderEvent

    /** In-book search failed (foliate-js threw while walking the book). */
    data class SearchFailed(val requestId: Long) : ReaderEvent

    /** One search hit: the matched text with some context before and after it. */
    data class SearchHit(val cfi: String, val before: String, val match: String, val after: String)

    /**
     * The user tapped an image in the text. [dataUrl] is the image itself; [token] identifies
     * the gallery foliate-js prepared for browsing the book's other images.
     */
    data class ImageClick(val dataUrl: String, val token: Long) : ReaderEvent

    /** The user tapped an AI-comment bubble; [cfi] is the paragraph's (docs/ai-comments.md §12). */
    data class CommentsTap(val cfi: String) : ReaderEvent

    /**
     * Auto reading: the scrolling started by [ReaderController.setAutoScroll] with [session] ended,
     * at the end of the book ([END]) or because something else moved or covered the page.
     */
    data class AutoScrollStopped(val reason: String, val session: Long?) : ReaderEvent {
        companion object {
            const val END = "end"
            const val NAVIGATION = "navigation"
        }
    }

    /**
     * The in-text highlight rules ran into something on this page: `invalid`, `limited`, `timeout`,
     * `unsupported` or `error` (docs/highlight-rules.md). Sent once per kind until the rules change.
     */
    data class HighlightRulesStatus(val status: String) : ReaderEvent

    /**
     * A text rule did not work as written (docs/text-rules.md). [ruleId] is null when the problem
     * is not one rule's.
     */
    data class TextRuleProblem(val kind: Kind, val ruleId: String?) : ReaderEvent {
        /** `status` of `text-filter.js`. */
        enum class Kind { INVALID, TIMEOUT, LIMITED, UNSUPPORTED }
    }

    companion object {
        /** Host-only handler (`book.js` `host-page-turn`); not part of upstream foliate-js. */
        const val PAGE_TURN = "zenPageTurn"

        fun parse(name: String, args: JsonArray): ReaderEvent? {
            val first = args.firstOrNull()
            return when (name) {
                "onLoadEnd" -> LoadEnd(rightToLeft = (first as? JsonObject)?.string("dir") == "rtl")
                "onReaderLoadError" -> LoadError((first as? JsonObject)?.string("name") ?: "Unknown")
                "onRelocated" -> (first as? JsonObject)?.toRelocated()
                "onSetToc" -> TocLoaded((first as? JsonArray)?.mapNotNull { (it as? JsonObject)?.toTocItem() }.orEmpty())
                "onClick" -> (first as? JsonObject)?.let { Tap(it.float("x") ?: 0.5f, it.float("y") ?: 0.5f) }
                "onSelectionEnd" -> (first as? JsonObject)?.toSelection()
                "onSelectionCleared" -> SelectionCleared
                "onAnnotationClick" -> (first as? JsonObject)?.toAnnotationTap()
                "handleBookmark" -> (first as? JsonObject)?.toBookmarkRequest()
                "renderAnnotations" -> AnnotationsWanted
                ReaderController.BOOKMARK_STATE -> BookmarkState((first as? JsonObject)?.string("cfi"))
                "translateText" -> (first as? JsonPrimitive)?.takeIf { it.isString }?.let { text ->
                    TranslateRequest(
                        text = text.content,
                        generation = (args.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                            ?.takeIf { it >= 0 && it == Math.floor(it) }?.toLong(),
                        prefetchPages = (args.getOrNull(2) as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0,
                    )
                    }
                "onTtsChapter" -> (first as? JsonObject)?.string("chapterTitle")?.let(::TtsChapter)
                "onTtsProgress" -> (first as? JsonObject)?.let { progress ->
                    val cfi = progress.string("cfi") ?: return@let null
                    val fraction = progress.float("percentage")?.takeIf { it.isFinite() } ?: return@let null
                    TtsProgress(cfi, fraction.coerceIn(0f, 1f))
                }
                "onSearch" -> (first as? JsonObject)?.toSearchEvent()
                PAGE_TURN -> PageTurnRequest(if (((first as? JsonObject)?.int("direction") ?: 1) < 0) -1 else 1)
                "onZenComments" -> (first as? JsonObject)?.string("cfi")?.let(::CommentsTap)
                "onAutoScrollStopped" -> (first as? JsonObject)?.let { stop ->
                    AutoScrollStopped(stop.string("reason") ?: return@let null, stop.long("session"))
                }
                "onCustomHighlightStatus" -> (first as? JsonPrimitive)?.takeIf { it.isString }?.let { HighlightRulesStatus(it.content) }
                "onImageClick" -> (first as? JsonObject)?.let { click ->
                    val image = click.string("image")?.takeIf { it.startsWith("data:image/") } ?: return@let null
                    ImageClick(image, click.long("token") ?: return@let null)
                }
                "onTextRuleStatus" -> (first as? JsonObject)?.let { status ->
                    TextRuleProblem.Kind.entries.firstOrNull { it.name.equals(status.string("status"), ignoreCase = true) }
                        ?.let { TextRuleProblem(it, status.string("id")) }
                }
                else -> null
            }
        }

        private fun JsonObject.toRelocated(): Relocated? {
            val cfi = string("cfi") ?: return null
            return Relocated(
                cfi = cfi,
                fraction = (float("percentage") ?: 0f).coerceIn(0f, 1f),
                chapterTitle = string("chapterTitle"),
                chapterHref = string("chapterHref"),
                chapterPage = int("chapterCurrentPage") ?: 0,
                chapterPages = int("chapterTotalPages") ?: 0,
                section = int("currentChapter") ?: 0,
                sections = int("totalChapters") ?: 0,
                userAction = (this["readingAction"] as? JsonPrimitive)?.booleanOrNull ?: false,
                bookmarkCfi = (this["bookmark"] as? JsonObject)
                    ?.takeIf { (it["exists"] as? JsonPrimitive)?.booleanOrNull == true }
                    ?.string("cfi"),
                pdfZoom = (this["pdfRegion"] as? JsonObject)?.float("zoom"),
                columns = (int("columns") ?: 1).coerceIn(1, 2),
            )
        }

        /**
         * `book.js` sends `{subitems: [{cfi, excerpt: {pre, match, post}}], label}` per chapter,
         * `{process}` for progress (also once more when done) and `{error: true}`.
         */
        private fun JsonObject.toSearchEvent(): ReaderEvent? {
            val requestId = long("requestId") ?: return null
            return when {
                (this["error"] as? JsonPrimitive)?.booleanOrNull == true -> SearchFailed(requestId)
                this["subitems"] is JsonArray -> SearchHits(
                    requestId = requestId,
                    chapter = string("label")?.trim().orEmpty(),
                    hits = (this["subitems"] as JsonArray).mapNotNull { item ->
                        val hit = item as? JsonObject ?: return@mapNotNull null
                        val excerpt = hit["excerpt"] as? JsonObject
                        SearchHit(
                            cfi = hit.string("cfi") ?: return@mapNotNull null,
                            before = excerpt?.string("pre").orEmpty(),
                            match = excerpt?.string("match").orEmpty(),
                            after = excerpt?.string("post").orEmpty(),
                        )
                    },
                )
                else -> float("process")?.takeIf { it.isFinite() }
                    ?.let { SearchProgress(requestId, it.coerceIn(0f, 1f)) }
            }
        }

        private fun JsonObject.toSelection(): SelectionEnd? {
            // Footnote popups are separate documents; their CFIs do not address the book.
            if ((this["footnote"] as? JsonPrimitive)?.booleanOrNull == true) return null
            val cfi = string("cfi") ?: return null
            val text = string("text")?.takeIf { it.isNotBlank() } ?: return null
            return SelectionEnd(
                cfi = cfi,
                text = text,
                rect = (this["pos"] as? JsonObject)?.toRect() ?: PageRect.CENTER,
                annotationIds = (this["annotationIds"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }.orEmpty(),
            )
        }

        private fun JsonObject.toAnnotationTap(): AnnotationTap? {
            val annotation = this["annotation"] as? JsonObject ?: return null
            val id = (annotation["id"] as? JsonPrimitive)?.longOrNull ?: return null
            if (AnnotationType.fromJs(annotation.string("type")) == AnnotationType.BOOKMARK) return null
            return AnnotationTap(
                id = id,
                cfi = annotation.string("value") ?: return null,
                rect = (this["pos"] as? JsonObject)?.toRect() ?: PageRect.CENTER,
            )
        }

        private fun JsonObject.toBookmarkRequest(): BookmarkRequest? {
            val detail = this["detail"] as? JsonObject ?: return null
            return BookmarkRequest(
                remove = (this["remove"] as? JsonPrimitive)?.booleanOrNull ?: false,
                cfi = detail.string("cfi") ?: return null,
                excerpt = detail.string("content").orEmpty(),
                fraction = (detail.float("percentage") ?: 0f).coerceIn(0f, 1f),
            )
        }

        private fun JsonObject.toRect() = PageRect(
            left = float("left") ?: 0f,
            top = float("top") ?: 0f,
            right = float("right") ?: 0f,
            bottom = float("bottom") ?: 0f,
        )

        private fun JsonObject.toTocItem(): TocItem? {
            val href = string("href") ?: return null
            return TocItem(
                label = string("label")?.trim().orEmpty(),
                href = href,
                level = int("level") ?: 1,
                startPercentage = float("startPercentage") ?: 0f,
                children = (this["subitems"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.toTocItem() }.orEmpty(),
            )
        }
    }
}

internal fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.float(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

/** Integral numbers only; JS sends every number as a double (`3` may arrive as `3.0`). */
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)
    ?.takeUnless { it.isString }?.doubleOrNull
    ?.takeIf { it.isFinite() && it == Math.floor(it) }?.toLong()

/**
 * foliate-js metadata values may be a plain string, a language map
 * (`{"en": "..."}`), a contributor (`{"name": ...}`) or a list of those.
 */
internal fun JsonElement?.displayText(): String? = when (this) {
    is JsonPrimitive -> content.takeIf { isString && content.isNotBlank() }?.trim()
    is JsonObject -> (this["name"] ?: values.firstOrNull()).displayText()
    is JsonArray -> mapNotNull { it.displayText() }.distinct().joinToString(", ").ifBlank { null }
    else -> null
}
