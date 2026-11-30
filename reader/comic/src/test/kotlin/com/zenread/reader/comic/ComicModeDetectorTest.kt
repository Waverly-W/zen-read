package com.zenread.reader.comic

import com.zenread.core.model.ComicReadingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicModeDetectorTest {
    private val tall = PageSize(800, 2000)
    private val normal = PageSize(800, 1200)

    private fun detect(sizes: List<PageSize?>, info: ComicInfo? = null, default: ComicReadingMode = ComicReadingMode.PAGED_LTR) =
        ComicModeDetector.detect(info, { sizes.getOrNull(it) }, sizes.size, default)

    @Test
    fun rightToLeftFromComicInfoWins() {
        assertEquals(ComicReadingMode.PAGED_RTL, detect(List(10) { tall }, ComicInfo(rightToLeft = true)))
    }

    @Test
    fun twoTallSamplesMakeAWebtoon() {
        // 20 pages: samples 6, 9, 12.
        val sizes = MutableList<PageSize?>(20) { normal }
        sizes[6] = tall
        sizes[12] = tall
        assertEquals(ComicReadingMode.WEBTOON, detect(sizes))
        sizes[12] = normal
        assertEquals(ComicReadingMode.PAGED_LTR, detect(sizes))
        // One inserted tall page elsewhere does not fool it.
        assertEquals(ComicReadingMode.PAGED_LTR, detect(List(20) { if (it == 0) tall else normal }))
    }

    @Test
    fun thresholdIsStrict() {
        val exact = PageSize(1000, 1800)
        assertEquals(ComicReadingMode.PAGED_VERTICAL, detect(List(10) { exact }, default = ComicReadingMode.PAGED_VERTICAL))
        assertEquals(ComicReadingMode.WEBTOON, detect(List(10) { PageSize(1000, 1801) }))
    }

    @Test
    fun unknownSizesAndSmallBooks() {
        assertEquals(ComicReadingMode.PAGED_LTR, detect(List(10) { null }))
        assertEquals(ComicReadingMode.PAGED_LTR, detect(emptyList()))
        assertEquals(ComicReadingMode.WEBTOON, detect(listOf(tall)))
        assertEquals(ComicReadingMode.PAGED_LTR, detect(listOf(normal)))
        // 2 pages: samples 0 and 1 (distinct), both must be tall.
        assertEquals(ComicReadingMode.WEBTOON, detect(listOf(tall, tall)))
        assertEquals(ComicReadingMode.PAGED_LTR, detect(listOf(tall, normal)))
        assertEquals(ComicReadingMode.PAGED_RTL, detect(List(10) { null }, default = ComicReadingMode.PAGED_RTL))
    }
}
