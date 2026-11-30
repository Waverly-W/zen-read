package com.zenread.reader.comic.render

import com.zenread.reader.comic.PageSize
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One list item of the webtoon viewer (docs/comic-reader.md §5.3): a horizontal band of a page.
 *
 * Source rows `[top, bottom)` are in page pixels. [heightPx] is the band's height on screen and
 * [gapPx] the empty space below it (only after a page's last strip). Pages of unknown size are one
 * placeholder item ([known] = false) of the viewport's height.
 */
data class ComicStrip(
    val page: Int,
    val strip: Int,
    val stripCount: Int,
    val top: Int,
    val bottom: Int,
    val heightPx: Int,
    val gapPx: Int,
    val known: Boolean,
) {
    /** Height of the whole list item, gap included. */
    val itemHeightPx: Int get() = heightPx + gapPx

    /** True when this item is the whole page (no region decoding needed). */
    val isWholePage: Boolean get() = stripCount == 1
}

/** A position in the webtoon: [page] and the viewport top's [offset] inside it, 0–100. */
data class ComicWebtoonPosition(val page: Int, val offset: Float)

/**
 * Maps webtoon list items to pages and strips and back. Built from the page sizes by [build].
 */
class ComicStripIndex private constructor(
    val strips: List<ComicStrip>,
    /** First item of each page. */
    private val firstItem: IntArray,
    /** Displayed height of each page (strips without gap). */
    private val pageHeightPx: IntArray,
) {
    val pageCount: Int get() = firstItem.size
    val itemCount: Int get() = strips.size

    fun firstItemOf(page: Int): Int = if (pageCount == 0) 0 else firstItem[page.coerceIn(0, pageCount - 1)]

    /** Displayed height of [page] without the gap. */
    fun pageHeightOf(page: Int): Int = if (pageCount == 0) 0 else pageHeightPx[page.coerceIn(0, pageCount - 1)]

    /**
     * The list item and pixel offset inside it that put the viewport top at [offset] percent
     * (0–100) of [page]. Out-of-range pages and offsets are clamped.
     */
    fun locate(page: Int, offset: Float): Pair<Int, Int> {
        if (pageCount == 0) return 0 to 0
        val p = page.coerceIn(0, pageCount - 1)
        val pagePx = (pageHeightPx[p] * (offset.coerceIn(0f, 100f) / 100f)).roundToInt()
        var item = firstItem[p]
        val end = if (p + 1 < pageCount) firstItem[p + 1] else strips.size
        var consumed = 0
        while (item < end - 1 && consumed + strips[item].heightPx <= pagePx) {
            consumed += strips[item].heightPx
            item++
        }
        return item to (pagePx - consumed).coerceIn(0, strips[item].heightPx)
    }

    /**
     * The position of a viewport whose top is [pxInItem] pixels into list item [item] — what
     * LazyListState reports as firstVisibleItemIndex / firstVisibleItemScrollOffset. A top inside
     * the gap after a page counts as the end (100) of that page.
     */
    fun positionOf(item: Int, pxInItem: Int): ComicWebtoonPosition {
        if (strips.isEmpty()) return ComicWebtoonPosition(0, 0f)
        val s = strips[item.coerceIn(0, strips.size - 1)]
        val height = pageHeightPx[s.page]
        if (height <= 0) return ComicWebtoonPosition(s.page, 0f)
        var before = 0
        for (i in firstItem[s.page] until item.coerceIn(0, strips.size - 1)) before += strips[i].heightPx
        val px = before + pxInItem.coerceIn(0, s.heightPx)
        return ComicWebtoonPosition(s.page, (px * 100f / height).coerceIn(0f, 100f))
    }

    companion object {
        /** Decoded strips are at most this tall (§5.3). */
        const val MAX_STRIP_DECODED_PX = 2048

        /**
         * @param sizes page sizes in page order; null or missing entries are unknown.
         * @param displayWidthPx width the pages are shown at (the viewer's width).
         * @param viewportHeightPx placeholder height for pages of unknown size.
         * @param gapPx space after every page but the last.
         */
        fun build(
            sizes: List<PageSize?>,
            pageCount: Int,
            displayWidthPx: Int,
            viewportHeightPx: Int,
            gapPx: Int = 0,
            maxStripDecodedPx: Int = MAX_STRIP_DECODED_PX,
        ): ComicStripIndex {
            val strips = ArrayList<ComicStrip>(pageCount)
            val first = IntArray(pageCount)
            val heights = IntArray(pageCount)
            val width = max(1, displayWidthPx)
            for (p in 0 until pageCount) {
                first[p] = strips.size
                val gap = if (p < pageCount - 1) max(0, gapPx) else 0
                val size = sizes.getOrNull(p)?.takeIf { it.width > 0 && it.height > 0 }
                if (size == null) {
                    val h = max(1, viewportHeightPx)
                    heights[p] = h
                    strips += ComicStrip(p, 0, 1, 0, 0, h, gap, known = false)
                    continue
                }
                // Decoded at the display width, never upscaled; shown at the display width.
                val decodeScale = min(1f, width.toFloat() / size.width)
                val decodedHeight = size.height * decodeScale
                val count = max(1, ceil(decodedHeight / maxStripDecodedPx).toInt())
                val displayScale = width.toFloat() / size.width
                val pageHeight = max(1, (size.height * displayScale).roundToInt())
                heights[p] = pageHeight
                for (i in 0 until count) {
                    val top = (size.height.toLong() * i / count).toInt()
                    val bottom = (size.height.toLong() * (i + 1) / count).toInt()
                    // Screen edges come from cumulative rounding, so strips never leave seams.
                    val screenTop = if (i == 0) 0 else (top * displayScale).roundToInt()
                    val screenBottom = if (i == count - 1) pageHeight else (bottom * displayScale).roundToInt()
                    strips += ComicStrip(
                        page = p,
                        strip = i,
                        stripCount = count,
                        top = top,
                        bottom = bottom,
                        heightPx = max(1, screenBottom - screenTop),
                        gapPx = if (i == count - 1) gap else 0,
                        known = true,
                    )
                }
            }
            return ComicStripIndex(strips, first, heights)
        }
    }
}
