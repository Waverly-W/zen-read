package com.zenread.feature.reader.aids

import com.zenread.reader.engine.BookPosition
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * What is left to read (docs/reading-aids.md §1). Pages are pages after the current one; null
 * means unknown.
 */
data class Remaining(
    val chapterPages: Int? = null,
    val bookPages: Int? = null,
    val chapterMinutes: Double? = null,
    val bookMinutes: Double? = null,
)

/** Pages a section took in the current layout, for converting bytes to pages. */
data class SectionPages(val pages: Int, val bytes: Double)

/** Pure estimates behind the reader's "time left"; see docs/reading-aids.md §1.3. */
object RemainingReading {
    /** Sections smaller than this (covers, title pages) say little about page density. */
    const val MIN_SAMPLE_BYTES = 3_000.0

    /**
     * A reflowable book. [chapterPage] of [chapterPages] (1-based) come from `onRelocated`;
     * [position] from `zen-reading-aids.js`. Time comes from [bytePace] (bytes per minute,
     * layout-independent) when known, else from [pagePace] (pages per minute; only pass it in
     * paginated mode, where a statistics "page" is a screen). [pagesPerByte] turns the bytes
     * after this chapter into pages.
     */
    fun reflowable(
        chapterPage: Int,
        chapterPages: Int,
        position: BookPosition?,
        bytePace: Double?,
        pagePace: Double?,
        pagesPerByte: Double?,
    ): Remaining {
        val chapterLeft = if (chapterPages > 0) (chapterPages - chapterPage).coerceAtLeast(0) else null
        val bookLeft = if (chapterLeft != null && position != null && pagesPerByte != null && pagesPerByte > 0) {
            chapterLeft + ((position.totalLeft - position.sectionLeft).coerceAtLeast(0.0) * pagesPerByte).roundToInt()
        } else {
            null
        }
        val byPace = bytePace?.takeIf { it > 0 }
        val byPages = pagePace?.takeIf { it > 0 }
        return when {
            byPace != null && position != null -> Remaining(
                chapterPages = chapterLeft,
                bookPages = bookLeft,
                chapterMinutes = position.sectionLeft / byPace,
                bookMinutes = position.totalLeft / byPace,
            )
            byPages != null -> Remaining(
                chapterPages = chapterLeft,
                bookPages = bookLeft,
                // Half of the current page is still to read, on average.
                chapterMinutes = chapterLeft?.let { (it + 0.5) / byPages },
                bookMinutes = bookLeft?.let { (it + 0.5) / byPages },
            )
            else -> Remaining(chapterPages = chapterLeft, bookPages = bookLeft)
        }
    }

    /**
     * PDF and comics: one section per page, [page] of [pages] (1-based). [pagePace] should come
     * from this book only, since a PDF page is not a screen of reflowed text.
     */
    fun fixedLayout(page: Int, pages: Int, pagePace: Double?): Remaining {
        if (pages <= 0) return Remaining()
        val left = (pages - page).coerceAtLeast(0)
        val minutes = pagePace?.takeIf { it > 0 }?.let { (left + 0.5) / it }
        return Remaining(chapterPages = left, bookPages = left, chapterMinutes = minutes, bookMinutes = minutes)
    }

    /**
     * Pages per byte over the sections seen in the current layout, ignoring tiny sections
     * unless nothing else is known. Null when nothing is known.
     */
    fun pagesPerByte(samples: Collection<SectionPages>): Double? {
        val valid = samples.filter { it.pages > 0 && it.bytes > 0 }
        val used = valid.filter { it.bytes >= MIN_SAMPLE_BYTES }.ifEmpty { valid }
        if (used.isEmpty()) return null
        return used.sumOf { it.pages } / used.sumOf { it.bytes }
    }

    /**
     * Minutes as shown: 0 means "under a minute"; under an hour rounds up (never promises less
     * than is left); longer rounds to the nearest 5 minutes, since it is a rough estimate.
     */
    fun roundMinutes(minutes: Double): Int = when {
        !minutes.isFinite() || minutes < 1 -> 0
        minutes < 60 -> ceil(minutes - 1e-9).toInt()
        else -> ((minutes / 5).roundToInt() * 5)
    }
}
