package com.zenread.data.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingPaceTest {
    private val rules = PaceRules.PAGES

    private fun sample(pages: Double, minutes: Double, book: Long = 1, endedAt: Long = 0) =
        PaceSample(book, pages, (minutes * 60_000).toLong(), endedAt)

    @Test
    fun tooLittleReadingGivesNoPace() {
        assertNull(ReadingPace.estimate(emptyList(), rules))
        // 9 minutes in total: under the 10-minute minimum.
        assertNull(ReadingPace.estimate(listOf(sample(9.0, 4.5), sample(9.0, 4.5, endedAt = 1)), rules))
    }

    @Test
    fun paceIsTotalAmountOverTotalTime() {
        val pace = ReadingPace.estimate(listOf(sample(20.0, 10.0), sample(40.0, 10.0, endedAt = 1)), rules)!!
        assertEquals(3.0, pace, 1e-9)
    }

    @Test
    fun shortStretchesAndImpossibleRatesAreDropped() {
        val samples = listOf(
            sample(20.0, 10.0),
            // Shorter than a minute.
            sample(30.0, 0.5, endedAt = 1),
            // 50 pages a minute: skimming or jumping.
            sample(500.0, 10.0, endedAt = 2),
            // No pages: the book was left open.
            sample(0.0, 30.0, endedAt = 3),
        )
        assertEquals(2.0, ReadingPace.estimate(samples, rules)!!, 1e-9)
    }

    @Test
    fun outliersFarFromTheMedianAreDropped() {
        val samples = listOf(
            sample(20.0, 10.0, endedAt = 1),
            sample(22.0, 10.0, endedAt = 2),
            sample(18.0, 10.0, endedAt = 3),
            // 0.3 pages a minute: mostly idle; more than 2.5× below the median of 2.
            sample(9.0, 30.0, endedAt = 4),
        )
        assertEquals(2.0, ReadingPace.estimate(samples, rules)!!, 1e-9)
    }

    @Test
    fun onlyTheNewestSamplesCount() {
        val old = (0 until 40).map { sample(10.0, 10.0, endedAt = it.toLong()) }
        val recent = (100 until 130).map { sample(20.0, 10.0, endedAt = it.toLong()) }
        assertEquals(2.0, ReadingPace.estimate(old + recent, rules)!!, 1e-9)
    }

    @Test
    fun bookPaceFallsBackToAllBooks() {
        val samples = listOf(
            sample(30.0, 10.0, book = 1),
            sample(10.0, 10.0, book = 2, endedAt = 1),
            sample(10.0, 10.0, book = 2, endedAt = 2),
        )
        val own = ReadingPace.forBook(samples, 2, rules)!!
        assertTrue(own.fromBook)
        assertEquals(1.0, own.perMinute, 1e-9)

        // Book 1 has only 10 minutes but meets the minimum on its own.
        assertTrue(ReadingPace.forBook(samples, 1, rules)!!.fromBook)

        // All books: rates 3, 1, 1; 3 is over 2.5× the median and dropped.
        val other = ReadingPace.forBook(samples, 3, rules)!!
        assertFalse(other.fromBook)
        assertEquals(1.0, other.perMinute, 1e-9)

        assertNull(ReadingPace.forBook(emptyList(), 3, rules))
    }

    @Test
    fun medianOfEvenAndOddLists() {
        assertEquals(2.0, ReadingPace.median(listOf(3.0, 1.0, 2.0)), 0.0)
        assertEquals(2.5, ReadingPace.median(listOf(4.0, 1.0, 2.0, 3.0)), 0.0)
    }

    @Test
    fun meterCountsSteadyReading() {
        val meter = PaceMeter()
        meter.onMove(0, 1_000.0, screen = 1_000.0, counted = true)
        meter.onMove(30_000, 2_000.0, screen = 1_000.0, counted = true)
        meter.onMove(60_000, 3_000.0, screen = 1_000.0, counted = true)
        assertEquals(2_000.0, meter.amount, 0.0)
        assertEquals(60_000L, meter.durationMs)
    }

    @Test
    fun meterIgnoresJumpsBackwardsPausesAndUncountedMoves() {
        val meter = PaceMeter()
        meter.onMove(0, 1_000.0, 1_000.0, true)
        // A jump far ahead.
        meter.onMove(30_000, 500_000.0, 1_000.0, true)
        // Going back.
        meter.onMove(60_000, 499_000.0, 1_000.0, true)
        // Ten minutes on one page.
        meter.onMove(660_000, 500_000.0, 1_000.0, true)
        // Re-layout or read-aloud.
        meter.onMove(690_000, 501_000.0, 1_000.0, false)
        // Too fast to be reading.
        meter.onMove(690_500, 502_000.0, 1_000.0, true)
        assertEquals(0.0, meter.amount, 0.0)
        assertEquals(0L, meter.durationMs)

        // Steady again; the interval starts at the last position.
        meter.onMove(720_500, 503_000.0, 1_000.0, true)
        assertEquals(1_000.0, meter.amount, 0.0)
        assertEquals(30_000L, meter.durationMs)

        meter.pause()
        meter.onMove(750_500, 504_000.0, 1_000.0, true)
        assertEquals(1_000.0, meter.amount, 0.0)
    }

    @Test
    fun codecRoundTripsUpsertsAndTrims() {
        var raw: String? = null
        raw = PaceSampleCodec.upsert(raw, "a", PaceSample(1, 1500.5, 60_000, 10), max = 2)
        raw = PaceSampleCodec.upsert(raw, "b", PaceSample(2, 3000.0, 120_000, 20), max = 2)
        // Same stretch saved again, longer now.
        raw = PaceSampleCodec.upsert(raw, "a", PaceSample(1, 2000.0, 90_000, 30), max = 2)
        assertEquals(
            listOf(PaceSample(2, 3000.0, 120_000, 20), PaceSample(1, 2000.0, 90_000, 30)),
            PaceSampleCodec.decode(raw),
        )
        raw = PaceSampleCodec.upsert(raw, "c", PaceSample(3, 1.0, 1, 40), max = 2)
        // Only the newest two remain.
        assertEquals(listOf(1L, 3L), PaceSampleCodec.decode(raw).map { it.bookId })
    }

    @Test
    fun codecDropsBrokenLines() {
        val raw = "a\t1\t100.0\t60000\t5\nbroken\nb\tx\t1\t1\t1\nc\t2\tNaN\t1\t1\n\t3\t1\t1\t1"
        assertEquals(listOf(PaceSample(1, 100.0, 60_000, 5)), PaceSampleCodec.decode(raw))
    }
}
