package com.zenread.feature.reader.stats

import com.zenread.core.database.BookFinishEntity
import com.zenread.core.database.BookReadingRow
import com.zenread.core.database.DayModeTotalRow
import com.zenread.core.database.FinishedBookRow
import com.zenread.core.database.ReadStretchRow
import com.zenread.core.database.ReadingSessionEntity
import com.zenread.core.database.ReadingStatsDao
import com.zenread.data.stats.ReadingStatsRepository
import com.zenread.reader.engine.ReaderEvent
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingTimeTrackerTest {
    private val clock = TestClock(LocalDateTime.of(2026, 11, 30, 21, 0))
    private val scope = TestScope()
    private val dao = RecordingDao()
    private val stats = ReadingStatsRepository(dao, clock, scope, StandardTestDispatcher(scope.testScheduler))
    private val tracker = ReadingTimeTracker(stats) { flowOf(false) }

    @After
    fun tearDown() {
        tracker.stop()
        scope.runCurrent()
    }

    private fun startReading() {
        tracker.start(BOOK, scope)
        scope.runCurrent()
        tracker.setForeground(true)
    }

    /** Stops the tracker and returns the final state of every stretch it wrote. */
    private fun stopAndCollect(): List<ReadingSessionEntity> {
        tracker.stop()
        scope.runCurrent()
        return dao.sessions.associateBy { it.uuid }.values.toList()
    }

    @Test
    fun pageMovesCountOneTurnPerNewPage() {
        startReading()
        tracker.onPageMove("page-0", 0f, section = 1, sections = 10)
        tracker.onPageMove("page-0", 0f, section = 1, sections = 10) // e.g. webtoon scrolling within a page
        tracker.onPageMove("page-1", 1 / 9f, section = 2, sections = 10)
        tracker.onPageMove("page-3", 3 / 9f, section = 4, sections = 10)
        tracker.onPageMove("page-1", 1 / 9f, section = 2, sections = 10) // going back is a move too
        clock.advanceSeconds(30)

        val stretches = stopAndCollect()
        assertEquals(4, stretches.sumOf { it.pages })
        assertEquals(30_000L, stretches.sumOf { it.endedAt - it.startedAt })
        assertTrue("nothing finished", dao.finishes.isEmpty())
    }

    @Test
    fun lastPageFinishesABookOfTwoOrMorePages() {
        startReading()
        tracker.onPageMove("page-0", 0f, section = 1, sections = 2)
        scope.runCurrent()
        assertTrue(dao.finishes.isEmpty())

        // Section rule, independent of the fraction (which may lag behind on the last page).
        tracker.onPageMove("page-1", 0.5f, section = 2, sections = 2)
        scope.runCurrent()
        assertEquals(listOf(BOOK), dao.finishes.map { it.bookId })

        tracker.onPageMove("page-0", 0f, section = 1, sections = 2)
        tracker.onPageMove("page-1", 1f, section = 2, sections = 2)
        scope.runCurrent()
        assertEquals("finished once", 1, dao.finishes.size)
    }

    @Test
    fun aSinglePageBookDoesNotFinishBySectionAlone() {
        startReading()
        tracker.onPageMove("page-0", 0f, section = 1, sections = 1)
        scope.runCurrent()
        assertTrue(dao.finishes.isEmpty())
    }

    @Test
    fun interactionsKeepTheTimerAlive() {
        startReading()
        repeat(3) {
            clock.advanceSeconds(120)
            tracker.onInteraction()
        }
        clock.advanceSeconds(60)
        val stretches = stopAndCollect()
        assertEquals("7 minutes, one stretch", listOf(7 * 60_000L), stretches.map { it.endedAt - it.startedAt })
    }

    @Test
    fun withoutInteractionTheTimerStopsAfterTheIdleTimeout() {
        startReading()
        clock.advanceSeconds(7 * 60)
        val stretches = stopAndCollect()
        assertEquals(listOf(3 * 60_000L), stretches.map { it.endedAt - it.startedAt })
    }

    @Test
    fun relocatedEventsGoThroughPageMoves() {
        startReading()
        fun relocated(cfi: String, section: Int, userAction: Boolean = true) = ReaderEvent.Relocated(
            cfi = cfi, fraction = section / 10f, chapterTitle = null, chapterHref = null, chapterPage = 1,
            chapterPages = 1, section = section, sections = 10, userAction = userAction,
        )
        tracker.onEvent(relocated("a", 1))
        tracker.onEvent(relocated("a", 1))
        tracker.onEvent(relocated("b", 2, userAction = false)) // re-layout: ignored
        tracker.onEvent(relocated("c", 3))
        tracker.onEvent(relocated("d", 10))
        clock.advanceSeconds(10)

        assertEquals(3, stopAndCollect().sumOf { it.pages })
        assertEquals(listOf(BOOK), dao.finishes.map { it.bookId })
    }

    @Test
    fun scrollingByItselfCountsScreensNotPositions() {
        startReading()
        fun relocated(cfi: String, page: Int) = ReaderEvent.Relocated(
            cfi = cfi, fraction = 0.1f, chapterTitle = null, chapterHref = null, chapterPage = page,
            chapterPages = 5, section = 2, sections = 10, userAction = true,
        )
        tracker.autoScrolling = true
        repeat(120) { second ->
            clock.advanceSeconds(1)
            tracker.onEvent(relocated("cfi-$second", page = 1 + second / 60))
        }

        val stretches = stopAndCollect()
        assertEquals(2, stretches.sumOf { it.pages })
        assertEquals(120_000L, stretches.sumOf { it.endedAt - it.startedAt })
    }

    @Test
    fun aPreviewedArticleIsTimedByItsUrlAndMovesToItsBookOnceSaved() {
        tracker.startArticle(ARTICLE, scope)
        scope.runCurrent()
        tracker.setForeground(true)
        tracker.onPageMove("a", 0.5f, section = 1, sections = 1)
        clock.advanceSeconds(40)
        tracker.onPageMove("b", 1f, section = 1, sections = 1)
        scope.runCurrent()
        assertTrue("no book to finish yet", dao.finishes.isEmpty())
        assertTrue(dao.sessions.all { it.bookId == null && it.articleUrl == ARTICLE })

        // Saved while still open: later writes and the earlier stretch go to the book.
        dao.articles[ARTICLE] = BOOK
        tracker.attachBook(BOOK)
        clock.advanceSeconds(20)
        tracker.onPageMove("c", 1f, section = 1, sections = 1)
        val stretches = stopAndCollect()
        assertTrue(stretches.all { it.bookId == BOOK && it.articleUrl == null })
        assertEquals(60_000L, stretches.sumOf { it.endedAt - it.startedAt })
        assertEquals(listOf(BOOK), dao.finishes.map { it.bookId })
    }

    private class RecordingDao : ReadingStatsDao {
        val sessions = mutableListOf<ReadingSessionEntity>()
        val finishes = mutableListOf<BookFinishEntity>()

        override suspend fun upsertSession(session: ReadingSessionEntity) {
            sessions += session
        }

        override suspend fun insertFinish(finish: BookFinishEntity): Long {
            if (finishes.any { it.bookId == finish.bookId }) return -1
            finishes += finish
            return finishes.size.toLong()
        }

        override suspend fun isFinished(bookId: Long) = finishes.any { it.bookId == bookId }
        override fun observeDayTotals(): Flow<List<DayModeTotalRow>> = emptyFlow()
        override fun observeBookTotals(): Flow<List<BookReadingRow>> = emptyFlow()
        override fun observeFinishedCount(): Flow<Int> = emptyFlow()
        override fun observeBookTotal(bookId: Long): Flow<Long> = emptyFlow()
        override suspend fun sessions(): List<ReadingSessionEntity> = sessions
        override fun observeSessionsBetween(fromDay: Long, toDay: Long): Flow<List<ReadingSessionEntity>> = emptyFlow()
        override fun observeReadStretchesBetween(fromDay: Long, toDay: Long): Flow<List<ReadStretchRow>> = emptyFlow()
        override fun observeFinishedBooks(): Flow<List<FinishedBookRow>> = emptyFlow()

        /** Book id of each saved article, by URL. */
        val articles = mutableMapOf<String, Long>()

        override suspend fun articleBookId(url: String): Long? = articles[url]

        override suspend fun attachArticleSessions(url: String, bookId: Long) {
            sessions.replaceAll { if (it.bookId == null && it.articleUrl == url) it.copy(bookId = bookId, articleUrl = null) else it }
        }

        override suspend fun attachArticleSessions(bookId: Long) {
            val url = articles.entries.firstOrNull { it.value == bookId }?.key ?: return
            attachArticleSessions(url, bookId)
        }
    }

    private class TestClock(start: LocalDateTime, private val zone: ZoneId = ZoneId.of("Asia/Shanghai")) : Clock() {
        private var millis = start.atZone(zone).toInstant().toEpochMilli()

        fun advanceSeconds(seconds: Long) {
            millis += seconds * 1_000
        }

        override fun getZone(): ZoneId = zone
        override fun withZone(zone: ZoneId): Clock = TestClock(LocalDateTime.ofInstant(instant(), zone), zone)
        override fun instant(): Instant = Instant.ofEpochMilli(millis)
        override fun millis(): Long = millis
    }

    private companion object {
        const val BOOK = 42L
        const val ARTICLE = "https://example.com/a"
    }
}
