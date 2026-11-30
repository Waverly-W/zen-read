package com.zenread.data.stats

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YearReportTest {
    private val book1 = ReportBook(1, "One", "A", null)
    private val book2 = ReportBook(2, "Two", "B", "/covers/2.jpg")
    private val books = mapOf(1L to book1, 2L to book2)

    /** A stretch starting at local [start] (in a zone [offsetMinutes] from UTC) lasting [minutes]. */
    private fun stretch(
        start: LocalDateTime,
        minutes: Long,
        bookId: Long = 1,
        mode: ReadingMode = ReadingMode.READ,
        offsetMinutes: Int = 480,
    ): SessionRecord {
        val startedAt = start.toInstant(ZoneOffset.ofTotalSeconds(offsetMinutes * 60)).toEpochMilli()
        return SessionRecord(bookId, mode, startedAt, startedAt + minutes * MINUTE, start.toLocalDate().toEpochDay(), offsetMinutes)
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int = 20, minute: Int = 0) =
        LocalDateTime.of(year, month, day, hour, minute)

    @Test
    fun hoursSplitAtEveryHourBoundary() {
        val buckets = YearReports.hourBuckets(listOf(stretch(at(2026, 3, 1, 9, 40), 90)))
        assertEquals(20 * MINUTE, buckets[9])
        assertEquals(60 * MINUTE, buckets[10])
        assertEquals(10 * MINUTE, buckets[11])
        assertEquals(90 * MINUTE, buckets.sum())
    }

    @Test
    fun hoursSplitAcrossMidnightIntoLateAndEarlyHours() {
        val buckets = YearReports.hourBuckets(listOf(stretch(at(2026, 3, 1, 23, 30), 60)))
        assertEquals(30 * MINUTE, buckets[23])
        assertEquals(30 * MINUTE, buckets[0])
    }

    @Test
    fun hoursUseEachStretchsOwnOffset() {
        // 20:00 in UTC+8 and 20:00 in UTC-5 are both evening reading, though 13 hours apart in UTC.
        val buckets = YearReports.hourBuckets(
            listOf(
                stretch(at(2026, 3, 1, 20), 30, offsetMinutes = 480),
                stretch(at(2026, 3, 2, 20), 30, offsetMinutes = -300),
            ),
        )
        assertEquals(60 * MINUTE, buckets[20])
        assertEquals(60 * MINUTE, buckets.sum())
    }

    @Test
    fun periodsCoverTheDay() {
        assertEquals(DayPeriod.LATE_NIGHT, DayPeriod.of(0))
        assertEquals(DayPeriod.LATE_NIGHT, DayPeriod.of(4))
        assertEquals(DayPeriod.MORNING, DayPeriod.of(5))
        assertEquals(DayPeriod.MORNING, DayPeriod.of(11))
        assertEquals(DayPeriod.AFTERNOON, DayPeriod.of(12))
        assertEquals(DayPeriod.EVENING, DayPeriod.of(18))
        assertEquals(DayPeriod.EVENING, DayPeriod.of(22))
        assertEquals(DayPeriod.LATE_NIGHT, DayPeriod.of(23))
    }

    @Test
    fun streakIsLongestRunOfConsecutiveDays() {
        val start = LocalDate.of(2026, 1, 1).toEpochDay()
        assertEquals(3, YearReports.longestStreak(listOf(start, start + 1, start + 2, start + 5, start + 1)))
        assertEquals(1, YearReports.longestStreak(listOf(start, start + 2)))
        assertEquals(0, YearReports.longestStreak(emptyList()))
    }

    @Test
    fun streakStopsAtTheYearBoundary() {
        // Dec 30, 2025 – Jan 2, 2026 is four days in a row, but only two of them are in 2026.
        val sessions = (0..3).map { stretch(LocalDateTime.of(2025, 12, 30, 20, 0).plusDays(it.toLong()), 10) }
        assertEquals(2, YearReports.build(2026, sessions, emptyList(), books).longestStreak)
        assertEquals(2, YearReports.build(2025, sessions, emptyList(), books).longestStreak)
    }

    @Test
    fun sumsMonthsAndModes() {
        val report = YearReports.build(
            2026,
            listOf(
                stretch(at(2026, 1, 5), 30),
                stretch(at(2026, 1, 20), 15, mode = ReadingMode.LISTEN),
                stretch(at(2026, 12, 31), 45),
                stretch(at(2025, 12, 31), 99), // another year
                stretch(at(2027, 1, 1), 99),
            ),
            emptyList(),
            books,
        )
        assertEquals(12, report.months.size)
        assertEquals(ModeTotal(readMs = 30 * MINUTE, listenMs = 15 * MINUTE), report.months[0])
        assertEquals(ModeTotal(readMs = 45 * MINUTE), report.months[11])
        assertTrue(report.months.subList(1, 11).all { it.totalMs == 0L })
        assertEquals(75 * MINUTE, report.readMs)
        assertEquals(15 * MINUTE, report.listenMs)
        assertEquals(3, report.daysRead)
    }

    @Test
    fun countsByStoredLocalDayEvenIfUtcIsInAnotherYear() {
        // 00:30 on Jan 1 in UTC+8 is still Dec 31 in UTC.
        val report = YearReports.build(2026, listOf(stretch(at(2026, 1, 1, 0, 30), 20)), emptyList(), books)
        assertEquals(20 * MINUTE, report.totalMs)
        assertEquals(20 * MINUTE, report.hours[0])
    }

    @Test
    fun favouriteWeekdayAndLongestDay() {
        // 2026-03-02 is a Monday, 2026-03-07 a Saturday.
        val report = YearReports.build(
            2026,
            listOf(
                stretch(at(2026, 3, 2), 40),
                stretch(at(2026, 3, 7), 30),
                stretch(at(2026, 3, 14), 30),
                stretch(at(2026, 3, 14, 9), 5, mode = ReadingMode.LISTEN),
            ),
            emptyList(),
            books,
        )
        assertEquals(DayOfWeek.SATURDAY, report.favouriteWeekday)
        assertEquals(65 * MINUTE, report.weekdays[DayOfWeek.SATURDAY])
        assertEquals(0L, report.weekdays[DayOfWeek.SUNDAY])
        assertEquals(7, report.weekdays.size)
        val longest = report.longestDay!!
        assertEquals(LocalDate.of(2026, 3, 2).toEpochDay(), longest.day)
        assertEquals(40 * MINUTE, longest.totalMs)
        assertEquals(DayPeriod.EVENING, report.favouritePeriod)
    }

    @Test
    fun topBooksByTimeAndFinishesInOrder() {
        val finishes = listOf(
            FinishedBook(book2, finishedAt = 2_000, day = LocalDate.of(2026, 6, 1).toEpochDay()),
            FinishedBook(book1, finishedAt = 1_000, day = LocalDate.of(2026, 2, 1).toEpochDay()),
            FinishedBook(ReportBook(3, "Old", "", null), finishedAt = 500, day = LocalDate.of(2025, 2, 1).toEpochDay()),
        )
        val report = YearReports.build(
            2026,
            listOf(
                stretch(at(2026, 1, 1), 10, bookId = 1),
                stretch(at(2026, 1, 2), 20, bookId = 2, mode = ReadingMode.LISTEN),
                stretch(at(2026, 1, 3), 5, bookId = 2),
                stretch(at(2026, 1, 4), 50, bookId = 9), // not in the book list
            ),
            finishes,
            books,
        )
        assertEquals(listOf(book2, book1), report.topBooks.map { it.book })
        assertEquals(25 * MINUTE, report.topBooks[0].totalMs)
        assertEquals(20 * MINUTE, report.topBooks[0].listenMs)
        assertEquals(listOf(book1, book2), report.finished.map { it.book })
    }

    @Test
    fun topBooksKeepsFive() {
        val many = (1L..8L).associateWith { ReportBook(it, "B$it", "", null) }
        val sessions = (1L..8L).map { stretch(at(2026, 5, 1), it, bookId = it) }
        val report = YearReports.build(2026, sessions, emptyList(), many)
        assertEquals(listOf(8L, 7L, 6L, 5L, 4L), report.topBooks.map { it.book.bookId })
    }

    @Test
    fun emptyYear() {
        val report = YearReports.build(2024, emptyList(), emptyList(), books)
        assertTrue(report.isEmpty)
        assertNull(report.longestDay)
        assertNull(report.favouriteWeekday)
        assertNull(report.favouritePeriod)
        assertEquals(0, report.longestStreak)
        assertEquals(24, report.hours.size)
    }

    @Test
    fun yearsNewestFirstWithCurrentYear() {
        val days = listOf(LocalDate.of(2024, 5, 1), LocalDate.of(2025, 1, 1), LocalDate.of(2024, 7, 1)).map { it.toEpochDay() }
        assertEquals(listOf(2026, 2025, 2024), YearReports.years(days, 2026))
        assertEquals(listOf(2026), YearReports.years(emptyList(), 2026))
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
