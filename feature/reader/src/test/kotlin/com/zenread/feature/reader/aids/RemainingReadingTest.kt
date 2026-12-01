package com.zenread.feature.reader.aids

import com.zenread.reader.engine.BookPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemainingReadingTest {
    // Section 2 of a 100 000-byte book: 3 000 of its 10 000 bytes left, 40 000 left in the book.
    private val position = BookPosition(2, 10_000.0, 3_000.0, 40_000.0, 100_000.0)

    @Test
    fun bytePaceGivesLayoutIndependentTimes() {
        val r = RemainingReading.reflowable(8, 10, position, bytePace = 1_000.0, pagePace = 2.0, pagesPerByte = 0.001)
        assertEquals(2, r.chapterPages)
        // 2 pages + 37 000 bytes × 0.001.
        assertEquals(39, r.bookPages)
        assertEquals(3.0, r.chapterMinutes!!, 1e-9)
        assertEquals(40.0, r.bookMinutes!!, 1e-9)
    }

    @Test
    fun pagePaceIsTheFallback() {
        val r = RemainingReading.reflowable(8, 10, position, bytePace = null, pagePace = 2.0, pagesPerByte = 0.001)
        assertEquals(1.25, r.chapterMinutes!!, 1e-9)
        assertEquals(19.75, r.bookMinutes!!, 1e-9)

        // Without a page density the book's pages, and so its time, are unknown.
        val noDensity = RemainingReading.reflowable(8, 10, position, null, 2.0, null)
        assertEquals(1.25, noDensity.chapterMinutes!!, 1e-9)
        assertNull(noDensity.bookPages)
        assertNull(noDensity.bookMinutes)
    }

    @Test
    fun withoutPaceOnlyPagesAreKnown() {
        val r = RemainingReading.reflowable(10, 10, position, null, null, 0.001)
        assertEquals(Remaining(chapterPages = 0, bookPages = 37), r)
        assertEquals(Remaining(), RemainingReading.reflowable(0, 0, null, 1_000.0, 2.0, 0.001))
    }

    @Test
    fun bytePaceNeedsAPosition() {
        val r = RemainingReading.reflowable(1, 4, null, bytePace = 1_000.0, pagePace = null, pagesPerByte = null)
        assertEquals(Remaining(chapterPages = 3), r)
    }

    @Test
    fun fixedLayoutCountsPages() {
        assertEquals(Remaining(5, 5, 2.75, 2.75), RemainingReading.fixedLayout(5, 10, 2.0))
        assertEquals(Remaining(0, 0, null, null), RemainingReading.fixedLayout(10, 10, null))
        assertEquals(Remaining(), RemainingReading.fixedLayout(1, 0, 2.0))
    }

    @Test
    fun pageDensityIgnoresTinySections() {
        val samples = listOf(SectionPages(1, 200.0), SectionPages(10, 20_000.0), SectionPages(5, 10_000.0))
        assertEquals(15.0 / 30_000.0, RemainingReading.pagesPerByte(samples)!!, 1e-12)
        // Only tiny sections: better than nothing.
        assertEquals(1.0 / 200.0, RemainingReading.pagesPerByte(listOf(SectionPages(1, 200.0)))!!, 1e-12)
        assertNull(RemainingReading.pagesPerByte(listOf(SectionPages(0, 5_000.0))))
        assertNull(RemainingReading.pagesPerByte(emptyList()))
    }

    @Test
    fun minutesRound() {
        assertEquals(0, RemainingReading.roundMinutes(0.4))
        assertEquals(0, RemainingReading.roundMinutes(Double.NaN))
        assertEquals(2, RemainingReading.roundMinutes(1.2))
        assertEquals(12, RemainingReading.roundMinutes(12.0))
        assertEquals(59, RemainingReading.roundMinutes(58.5))
        assertEquals(60, RemainingReading.roundMinutes(61.0))
        assertEquals(205, RemainingReading.roundMinutes(203.0))
    }
}
