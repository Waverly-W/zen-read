package com.zenread.feature.reader.comic

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.ComicTapAction
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme
import com.zenread.data.stats.FinishRule
import com.zenread.reader.comic.ComicLocations
import com.zenread.reader.comic.comicTapAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicReadingTest {
    @Test
    fun fractionIsPageOverLastPage() {
        assertEquals(0f, ComicReading.fraction(0, 5), 0f)
        assertEquals(0.5f, ComicReading.fraction(2, 5), 0f)
        assertEquals(1f, ComicReading.fraction(4, 5), 0f)
        // A single page is the whole book.
        assertEquals(1f, ComicReading.fraction(0, 1), 0f)
        // Out of range is clamped.
        assertEquals(1f, ComicReading.fraction(9, 5), 0f)
    }

    @Test
    fun pageAtRoundsToNearestPage() {
        assertEquals(0, ComicReading.pageAt(0f, 200))
        assertEquals(199, ComicReading.pageAt(1f, 200))
        assertEquals(100, ComicReading.pageAt(0.5f, 201))
        assertEquals(0, ComicReading.pageAt(0.7f, 1))
        // Round trip for every page.
        for (page in 0 until 37) assertEquals(page, ComicReading.pageAt(ComicReading.fraction(page, 37), 37))
    }

    @Test
    fun statsOnlyFinishOnTheLastPageOfTwoOrMore() {
        // Section = page + 1 of the page count, no chapter pages (§9.4).
        fun finished(page: Int, count: Int) =
            FinishRule.isFinished(ComicReading.statsFraction(page, count), page + 1, count, 0, 0)
        assertFalse(finished(0, 10))
        assertFalse(finished(8, 10))
        assertTrue(finished(9, 10))
        assertTrue(finished(1, 2))
        // A one-page comic's progress fraction is 1.0, which alone would count as finished.
        assertTrue(FinishRule.isFinished(ComicReading.fraction(0, 1), 1, 1, 0, 0))
        assertFalse(finished(0, 1))
    }

    @Test
    fun bookmarksMatchByResolvedPage() {
        val pages = listOf("001.jpg", "002.jpg", "003.JPG", "004.jpg")
        // The 0.6.0 order dropped upper-case extensions: page 3 there was 004.jpg.
        val legacy = listOf("001.jpg", "002.jpg", "004.jpg")
        val pageOf = { cfi: String -> ComicLocations.resolve(cfi, pages, legacy).page }
        val named = bookmark(1, ComicLocations.encode(2, "003.JPG"))
        val old = bookmark(2, "epubcfi(/6/6)") // legacy page 2 = 004.jpg = page 3 now
        val note = bookmark(3, ComicLocations.encode(0, "001.jpg"), AnnotationType.HIGHLIGHT)
        val all = listOf(named, old, note)

        assertEquals(named, ComicReading.bookmarkOn(2, all, pageOf))
        assertEquals(old, ComicReading.bookmarkOn(3, all, pageOf))
        // Only bookmarks count.
        assertNull(ComicReading.bookmarkOn(0, all, pageOf))
        assertNull(ComicReading.bookmarkOn(1, all, pageOf))
    }

    @Test
    fun bookmarkWithWebtoonOffsetStillMatchesItsPage() {
        val pages = listOf("a.png", "b.png")
        val pageOf = { cfi: String -> ComicLocations.resolve(cfi, pages, pages).page }
        val mark = bookmark(1, ComicLocations.encode(1, "b.png", 40f))
        assertNotNull(ComicReading.bookmarkOn(1, listOf(mark), pageOf))
    }

    @Test
    fun throttleLetsOneEventThroughPerInterval() {
        var now = 0L
        val throttle = Throttle(30_000L) { now }
        assertTrue(throttle.tryPass())
        now = 10_000L
        assertFalse(throttle.tryPass())
        now = 30_000L
        assertTrue(throttle.tryPass())
        now = 30_001L
        assertFalse(throttle.tryPass())
        throttle.reset()
        assertTrue(throttle.tryPass())
    }

    @Test
    fun menuLabelSitsInAMenuZone() {
        for (scheme in ComicTapScheme.entries) {
            for (invert in ComicTapInvert.entries) {
                for (rtl in listOf(false, true)) {
                    val at = menuLabelPosition(scheme, invert, rtl)
                    assertNotNull("$scheme $invert $rtl", at)
                    val (x, y) = at!!
                    assertEquals(ComicTapAction.MENU, comicTapAction(x, y, scheme, invert, rtl, chromeVisible = false))
                }
            }
        }
        // Three columns: the menu is the middle.
        assertEquals(0.5f, menuLabelPosition(ComicTapScheme.THIRDS, ComicTapInvert.NONE, false)!!.first, 0.05f)
    }

    private fun bookmark(id: Long, cfi: String, type: AnnotationType = AnnotationType.BOOKMARK) =
        Annotation(id, BOOK, type, cfi, "", "", "FFEB3B", null, 0f, 0L, 0L)

    private companion object {
        const val BOOK = 7L
    }
}
