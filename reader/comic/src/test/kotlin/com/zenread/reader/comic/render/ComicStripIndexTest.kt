package com.zenread.reader.comic.render

import com.zenread.reader.comic.PageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicStripIndexTest {
    private fun build(vararg sizes: PageSize?, gap: Int = 0, width: Int = 1080, height: Int = 2400) =
        ComicStripIndex.build(sizes.toList(), sizes.size, width, height, gap)

    @Test fun ordinaryPagesAreOneItemEach() {
        val index = build(PageSize(1080, 1600), PageSize(540, 800))
        assertEquals(2, index.itemCount)
        assertEquals(listOf(1600, 1600), index.strips.map { it.heightPx })
        assertTrue(index.strips.all { it.isWholePage && it.known })
        assertEquals(1, index.firstItemOf(1))
    }

    @Test fun longPagesAreSplitIntoStripsOfAtMost2048DecodedPixels() {
        // 800×40000 at 1080 wide: decoded at 800 wide (no upscaling) → 40000 decoded rows → 20 strips.
        val index = build(PageSize(800, 40000))
        assertEquals(20, index.itemCount)
        val strips = index.strips
        assertEquals(0, strips.first().top)
        assertEquals(40000, strips.last().bottom)
        strips.zipWithNext().forEach { (a, b) -> assertEquals(a.bottom, b.top) }
        assertTrue(strips.all { it.bottom - it.top <= 2048 })
        // Displayed 1.35× wider: page height 54000, strips add up exactly (no seams).
        assertEquals(54000, strips.sumOf { it.heightPx })
        assertEquals(54000, index.pageHeightOf(0))
        assertFalse(strips.first().isWholePage)
    }

    @Test fun wideSourcesAreMeasuredAfterDecodingAtScreenWidth() {
        // 2160×4000 decodes at half size → 2000 rows ≤ 2048 → one item.
        assertEquals(1, build(PageSize(2160, 4000)).itemCount)
        // 2160×4200 → 2100 decoded rows → two strips.
        val index = build(PageSize(2160, 4200))
        assertEquals(2, index.itemCount)
        assertEquals(2100, index.strips.sumOf { it.heightPx })
    }

    @Test fun unknownPagesArePlaceholdersOfTheViewportHeight() {
        val index = build(null, PageSize(1080, 1000), PageSize(0, 0))
        assertEquals(listOf(false, true, false), index.strips.map { it.known })
        assertEquals(listOf(2400, 1000, 2400), index.strips.map { it.heightPx })
        // Sizes shorter than the page count are unknown too.
        val short = ComicStripIndex.build(listOf(PageSize(1080, 1000)), 3, 1080, 2400, 0)
        assertEquals(3, short.itemCount)
        assertFalse(short.strips[2].known)
    }

    @Test fun gapFollowsEveryPageButTheLast() {
        val index = build(PageSize(1080, 1000), PageSize(800, 40000), PageSize(1080, 1000), gap = 24)
        val gaps = index.strips.map { it.gapPx }
        assertEquals(24, gaps.first())
        // Only the long page's last strip carries the gap.
        assertEquals(19, gaps.drop(1).take(20).count { it == 0 })
        assertEquals(24, gaps[20])
        assertEquals(0, gaps.last())
    }

    @Test fun locateAndPositionRoundTrip() {
        val index = build(PageSize(1080, 1000), PageSize(800, 40000), PageSize(1080, 1000), gap = 24)
        for (page in 0..2) {
            for (offset in listOf(0f, 12.5f, 37.5f, 50f, 99f)) {
                val (item, px) = index.locate(page, offset)
                val pos = index.positionOf(item, px)
                assertEquals(page, pos.page)
                assertEquals(offset, pos.offset, 0.01f)
            }
        }
    }

    @Test fun locateFindsTheRightStrip() {
        val index = build(PageSize(1080, 1000), PageSize(800, 40000))
        // Page 1 is 54000 px high in 20 strips of 2700 px; 37.5% = 20250 px → strip 7, 1350 px in.
        assertEquals(1 + 7 to 1350, index.locate(1, 37.5f))
        assertEquals(1 to 0, index.locate(1, 0f))
        // 100% is the bottom edge of the last strip.
        assertEquals(20 to 2700, index.locate(1, 100f))
    }

    @Test fun locateClampsOutOfRangeInput() {
        val index = build(PageSize(1080, 1000), PageSize(1080, 1000))
        assertEquals(1 to 0, index.locate(7, 0f))
        assertEquals(0 to 0, index.locate(-3, -10f))
        assertEquals(1 to 1000, index.locate(1, 250f))
    }

    @Test fun topInsideTheGapCountsAsTheEndOfThePage() {
        val index = build(PageSize(1080, 1000), PageSize(1080, 1000), gap = 24)
        assertEquals(ComicWebtoonPosition(0, 100f), index.positionOf(0, 1010))
        assertEquals(ComicWebtoonPosition(0, 50f), index.positionOf(0, 500))
    }

    @Test fun emptyComic() {
        val index = ComicStripIndex.build(emptyList(), 0, 1080, 2400, 0)
        assertEquals(0, index.itemCount)
        assertEquals(0 to 0, index.locate(0, 50f))
        assertEquals(ComicWebtoonPosition(0, 0f), index.positionOf(0, 0))
    }
}
