package com.zenread.reader.comic

import com.zenread.core.model.ComicDoublePage

/**
 * One screen in double-page mode: [first] alone, or [first] and [second] side by side.
 * Pages are in reading order; right-to-left puts [second] on the left (§6).
 */
data class ComicSpread(val first: Int, val second: Int? = null) {
    val pages: List<Int> get() = listOfNotNull(first, second)

    operator fun contains(page: Int): Boolean = page == first || page == second
}

/** Double-page pairing (docs/comic-reader.md §6, Kavita's rules). */
object ComicSpreads {
    /**
     * Pairs pages for double-page mode:
     * - the first page (cover) is alone;
     * - a wide page (wider than tall, or in [infoDoublePages] from ComicInfo) is alone, so the
     *   pages next to it are never paired with it;
     * - when [offset] is odd, the first page that would start a pair is shown alone instead,
     *   shifting every later pair by one (only its parity matters);
     * - a last page left over is alone.
     * Unknown sizes count as ordinary pages, so pairs may change once all sizes are known.
     */
    fun pair(sizes: List<PageSize?>, offset: Int, infoDoublePages: Set<Int> = emptySet()): List<ComicSpread> {
        fun wide(page: Int) = page in infoDoublePages || sizes[page]?.isWide == true
        val spreads = ArrayList<ComicSpread>(sizes.size / 2 + 1)
        var shift = offset.mod(2) == 1
        var i = 0
        while (i < sizes.size) {
            if (i == 0 || wide(i) || i + 1 >= sizes.size || wide(i + 1)) {
                spreads += ComicSpread(i)
                i++
            } else if (shift) {
                shift = false
                spreads += ComicSpread(i)
                i++
            } else {
                spreads += ComicSpread(i, i + 1)
                i += 2
            }
        }
        return spreads
    }

    /**
     * Whether the paged viewer shows two pages per screen (§6): ON always, OFF never, AUTO in
     * landscape or once the viewer is at least [AUTO_MIN_WIDTH_DP] wide (tablets in portrait).
     */
    fun enabled(doublePage: ComicDoublePage, widthDp: Float, heightDp: Float): Boolean = when (doublePage) {
        ComicDoublePage.ON -> true
        ComicDoublePage.OFF -> false
        ComicDoublePage.AUTO -> widthDp > heightDp || widthDp >= AUTO_MIN_WIDTH_DP
    }

    /** Width from which [ComicDoublePage.AUTO] pairs pages in portrait. */
    const val AUTO_MIN_WIDTH_DP = 600f

    /** The index of the spread showing [page], or -1. */
    fun spreadOf(spreads: List<ComicSpread>, page: Int): Int = spreads.indexOfFirst { page in it }
}
