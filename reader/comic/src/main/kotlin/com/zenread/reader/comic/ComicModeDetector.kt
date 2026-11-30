package com.zenread.reader.comic

import com.zenread.core.model.ComicReadingMode

/** Picks a reading mode for a book without its own setting (docs/comic-reader.md §6). */
object ComicModeDetector {
    /** Where pages are sampled, as fractions of the page count. */
    val SAMPLES = floatArrayOf(0.30f, 0.45f, 0.60f)

    /** A page this much taller than wide is a webtoon strip (Kotatsu's threshold). */
    const val TALL_RATIO = 1.8f

    /**
     * ComicInfo `Manga=YesAndRightToLeft` → [ComicReadingMode.PAGED_RTL]. Otherwise samples
     * the pages at 30 %, 45 % and 60 %: two or more taller than [TALL_RATIO] × their width →
     * [ComicReadingMode.WEBTOON] (when fewer than two distinct pages can be sampled, all of
     * them must be tall). Unknown sizes count as not tall. Else [default].
     */
    fun detect(
        info: ComicInfo?,
        sizes: (Int) -> PageSize?,
        pageCount: Int,
        default: ComicReadingMode,
    ): ComicReadingMode {
        if (info?.rightToLeft == true) return ComicReadingMode.PAGED_RTL
        if (pageCount <= 0) return default
        val samples = SAMPLES.map { (pageCount * it).toInt().coerceIn(0, pageCount - 1) }.distinct()
        val tall = samples.count { index -> sizes(index)?.let { it.height > TALL_RATIO * it.width } == true }
        return if (tall >= minOf(2, samples.size)) ComicReadingMode.WEBTOON else default
    }
}
