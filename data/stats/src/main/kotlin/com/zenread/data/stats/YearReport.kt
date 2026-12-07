package com.zenread.data.stats

import java.time.DayOfWeek
import java.time.LocalDate

/** One stored stretch, as the yearly report needs it (see `reading_sessions`). */
data class SessionRecord(
    /** Null for an article read in preview and not saved: its time counts, it is in no list. */
    val bookId: Long?,
    val mode: ReadingMode,
    /** UTC epoch milliseconds. */
    val startedAt: Long,
    val endedAt: Long,
    /** Local date of [startedAt] at write time, as an epoch day. */
    val localDay: Long,
    /** UTC offset of the device's zone at [startedAt]. */
    val utcOffsetMinutes: Int,
) {
    val durationMs: Long get() = (endedAt - startedAt).coerceAtLeast(0)
}

/** Title and cover of a book, for lists in the report. */
data class ReportBook(
    val bookId: Long,
    val title: String,
    val author: String,
    val coverPath: String?,
)

data class FinishedBook(
    val book: ReportBook,
    val finishedAt: Long,
    /** Local date of the finish, as an epoch day. */
    val day: Long,
)

data class BookTime(val book: ReportBook, val totalMs: Long, val listenMs: Long)

/** Reading and listening time of one month (or other bucket). */
data class ModeTotal(val readMs: Long = 0, val listenMs: Long = 0) {
    val totalMs: Long get() = readMs + listenMs
}

/** Parts of the day for the time-of-day summary: 5–12, 12–18, 18–23 and 23–5 o'clock. */
enum class DayPeriod {
    MORNING,
    AFTERNOON,
    EVENING,
    LATE_NIGHT,
    ;

    companion object {
        /** The period local [hour] (0–23) belongs to. */
        fun of(hour: Int): DayPeriod = when (hour) {
            in 5..11 -> MORNING
            in 12..17 -> AFTERNOON
            in 18..22 -> EVENING
            else -> LATE_NIGHT
        }
    }
}

/** Everything the yearly report shows for [year]. */
data class YearReport(
    val year: Int,
    val readMs: Long,
    val listenMs: Long,
    val daysRead: Int,
    /** Longest run of consecutive reading days inside the year. */
    val longestStreak: Int,
    /** In the order they were finished. */
    val finished: List<FinishedBook>,
    /** Most read first, at most [YearReports.TOP_BOOKS]. */
    val topBooks: List<BookTime>,
    /** January first, always 12 entries. */
    val months: List<ModeTotal>,
    /** Time per local hour 0–23, always 24 entries. */
    val hours: List<Long>,
    /** Time per weekday, all seven present. */
    val weekdays: Map<DayOfWeek, Long>,
    /** The day with the most time, or null without any. */
    val longestDay: DayTotal?,
) {
    val totalMs: Long get() = readMs + listenMs
    val isEmpty: Boolean get() = totalMs <= 0 && finished.isEmpty()

    val periods: Map<DayPeriod, Long>
        get() = DayPeriod.entries.associateWith { period ->
            hours.withIndex().filter { DayPeriod.of(it.index) == period }.sumOf { it.value }
        }

    val favouritePeriod: DayPeriod? get() = periods.maxByPositive()

    val favouriteWeekday: DayOfWeek? get() = weekdays.maxByPositive()

    private fun <K> Map<K, Long>.maxByPositive(): K? =
        entries.filter { it.value > 0 }.maxByOrNull { it.value }?.key
}

/** Pure aggregation for [YearReport]. */
object YearReports {
    const val TOP_BOOKS = 5
    private const val HOUR = 3_600_000L
    private const val MINUTE = 60_000L

    fun firstDay(year: Int): Long = LocalDate.of(year, 1, 1).toEpochDay()
    fun lastDay(year: Int): Long = LocalDate.of(year, 12, 31).toEpochDay()

    /**
     * Builds the report of [year]. Stretches count by their stored local day; [books] gives
     * titles for the top list (books missing from it are left out of that list only).
     */
    fun build(
        year: Int,
        sessions: List<SessionRecord>,
        finishes: List<FinishedBook>,
        books: Map<Long, ReportBook>,
    ): YearReport {
        val range = firstDay(year)..lastDay(year)
        val inYear = sessions.filter { it.localDay in range && it.durationMs > 0 }
        val days = ReadingStats.aggregateByDay(inYear.map { DayModeTotal(it.localDay, it.mode, it.durationMs, 0) })

        val months = MutableList(12) { ModeTotal() }
        for (day in days.values) {
            val index = LocalDate.ofEpochDay(day.day).monthValue - 1
            val month = months[index]
            months[index] = ModeTotal(month.readMs + day.readMs, month.listenMs + day.listenMs)
        }

        val weekdays = DayOfWeek.entries.associateWith { 0L }.toMutableMap()
        for (day in days.values) {
            val weekday = LocalDate.ofEpochDay(day.day).dayOfWeek
            weekdays[weekday] = weekdays.getValue(weekday) + day.totalMs
        }

        val topBooks = inYear.groupBy { it.bookId }
            .mapNotNull { (bookId, stretches) ->
                val book = books[bookId ?: return@mapNotNull null] ?: return@mapNotNull null
                BookTime(
                    book,
                    totalMs = stretches.sumOf { it.durationMs },
                    listenMs = stretches.filter { it.mode == ReadingMode.LISTEN }.sumOf { it.durationMs },
                )
            }
            .sortedByDescending { it.totalMs }
            .take(TOP_BOOKS)

        return YearReport(
            year = year,
            readMs = days.values.sumOf { it.readMs },
            listenMs = days.values.sumOf { it.listenMs },
            daysRead = days.values.count { it.totalMs > 0 },
            longestStreak = longestStreak(days.values.filter { it.totalMs > 0 }.map { it.day }),
            finished = finishes.filter { it.day in range }.sortedBy { it.finishedAt },
            topBooks = topBooks,
            months = months,
            hours = hourBuckets(inYear).toList(),
            weekdays = weekdays,
            longestDay = days.values.filter { it.totalMs > 0 }
                .maxWithOrNull(compareBy<DayTotal> { it.totalMs }.thenBy { -it.day }),
        )
    }

    /**
     * Time per local hour of day. A stretch's local time is its UTC time plus its stored
     * offset; a stretch is split at every hour boundary it crosses (including midnight).
     */
    fun hourBuckets(sessions: Iterable<SessionRecord>): LongArray {
        val buckets = LongArray(24)
        for (session in sessions) {
            val offset = session.utcOffsetMinutes * MINUTE
            var cursor = session.startedAt + offset
            val end = session.endedAt + offset
            while (cursor < end) {
                val hourIndex = Math.floorDiv(cursor, HOUR)
                val next = minOf((hourIndex + 1) * HOUR, end)
                buckets[Math.floorMod(hourIndex, 24L).toInt()] += next - cursor
                cursor = next
            }
        }
        return buckets
    }

    /** Longest run of consecutive epoch days in [days] (any order, duplicates allowed). */
    fun longestStreak(days: Iterable<Long>): Int {
        var best = 0
        var run = 0
        var previous: Long? = null
        for (day in days.toSortedSet()) {
            run = if (previous != null && day == previous + 1) run + 1 else 1
            best = maxOf(best, run)
            previous = day
        }
        return best
    }

    /** Years that have reading time or a finish, newest first; [currentYear] is always included. */
    fun years(dataDays: Iterable<Long>, currentYear: Int): List<Int> =
        (dataDays.map { LocalDate.ofEpochDay(it).year } + currentYear).distinct().sortedDescending()
}
