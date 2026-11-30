package com.zenread.feature.reader.comic

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import kotlin.math.roundToInt

/** Pure rules of the comic reader (docs/comic-reader.md §9), kept apart from Android for tests. */
internal object ComicReading {

    /**
     * Book fraction saved with the progress (§9.2): page / (pages − 1), 1.0 on the last page and
     * for a single-page comic.
     */
    fun fraction(page: Int, pageCount: Int): Float = when {
        pageCount <= 1 -> 1f
        else -> (page.coerceIn(0, pageCount - 1).toFloat() / (pageCount - 1))
    }

    /**
     * Fraction reported to reading statistics. Same as [fraction], except that a single-page
     * comic reports 0: its [fraction] is 1.0, which `FinishRule` counts as finished at 99 %, so
     * the first webtoon scroll (or any move) would mark it read just by opening it. `FinishRule`
     * only judges by section for two pages or more (§9.4); a one-page comic never "finishes".
     */
    fun statsFraction(page: Int, pageCount: Int): Float = if (pageCount < 2) 0f else fraction(page, pageCount)

    /** The page a progress-bar fraction points at. */
    fun pageAt(fraction: Float, pageCount: Int): Int = when {
        pageCount <= 1 -> 0
        else -> (fraction.coerceIn(0f, 1f) * (pageCount - 1)).roundToInt()
    }

    /**
     * The bookmark on [page], if any (§9.3). Bookmarks are compared by the page they resolve to,
     * not by string, so an old `epubcfi(/6/N)` bookmark on the same page counts.
     */
    fun bookmarkOn(page: Int, annotations: List<Annotation>, pageOf: (String) -> Int): Annotation? =
        annotations.firstOrNull { it.type == AnnotationType.BOOKMARK && pageOf(it.cfi) == page }
}

/**
 * Lets at most one event through every [intervalMs]; for keeping the reading timer alive while
 * a webtoon page scrolls (§9.4) without reporting every scroll step.
 */
internal class Throttle(private val intervalMs: Long, private val now: () -> Long) {
    private var last = Long.MIN_VALUE

    /** True when the event should go through. */
    fun tryPass(): Boolean {
        val t = now()
        if (last != Long.MIN_VALUE && t - last < intervalMs) return false
        last = t
        return true
    }

    fun reset() {
        last = Long.MIN_VALUE
    }
}
