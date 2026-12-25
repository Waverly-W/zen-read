package com.zenread.data.stats

import com.zenread.core.database.FinishedBookRow
import com.zenread.core.database.ReadingSessionEntity
import com.zenread.core.database.ReadingStatsDao
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Finished books and the yearly report (§19), read from the statistics tables. */
@Singleton
class YearReportRepository @Inject constructor(
    private val dao: ReadingStatsDao,
    @StatsClock private val clock: Clock,
) {
    // Room re-runs these queries on every saved reading position (they join `books`); the report
    // is only rebuilt when one of their results really changed.
    private fun dayTotals() = dao.observeDayTotals().distinctUntilChanged()
    private fun finishedBooks() = dao.observeFinishedBooks().distinctUntilChanged()

    /** Every finished book, in finish order. */
    fun observeFinishedBooks(): Flow<List<FinishedBook>> = finishedBooks().map { rows -> rows.map { it.asFinished() } }

    /** Years with any reading time or finish, newest first; always includes the current year. */
    fun observeYears(): Flow<List<Int>> = combine(dayTotals(), finishedBooks()) { days, finishes ->
        YearReports.years(days.map { it.day } + finishes.map { it.day }, currentYear())
    }

    fun observeReport(year: Int): Flow<YearReport> = combine(
        dao.observeSessionsBetween(YearReports.firstDay(year), YearReports.lastDay(year)).distinctUntilChanged(),
        finishedBooks(),
        dao.observeBookTotals().distinctUntilChanged(),
    ) { sessions, finishes, books ->
        YearReports.build(
            year = year,
            sessions = sessions.mapNotNull { it.asRecord() },
            finishes = finishes.map { it.asFinished() },
            books = books.associate { it.bookId to ReportBook(it.bookId, it.title, it.author, it.coverPath) },
        )
    }

    fun currentYear(): Int = Instant.ofEpochMilli(clock.millis()).atZone(clock.zone).year

    private fun FinishedBookRow.asFinished() =
        FinishedBook(ReportBook(bookId, title, author, coverPath), finishedAt, day)

    private fun ReadingSessionEntity.asRecord(): SessionRecord? {
        val mode = runCatching { ReadingMode.valueOf(mode) }.getOrNull() ?: return null
        return SessionRecord(bookId, mode, startedAt, endedAt, localDay, utcOffsetMinutes)
    }
}
