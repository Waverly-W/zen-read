package com.zenread.feature.widget

import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.model.AnnotationType
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookRepository
import com.zenread.data.stats.ReadingGoalsRepository
import com.zenread.data.stats.ReadingStats
import com.zenread.data.stats.ReadingStatsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/** What the "continue reading" widget shows. */
data class ContinueReadingData(
    val bookId: Long,
    val title: String,
    val author: String,
    val coverPath: String?,
    /** Whole percent, 0–100. */
    val percent: Int,
)

/** What the "daily quote" widget shows; [quote] null means there are no highlights. */
data class DailyQuoteData(
    val day: Long,
    val shift: Int,
    val quote: QuoteCandidate?,
)

/**
 * Every database read the widgets make, in one place. Runs on the IO dispatcher, so callers on
 * the main thread (Glance compositions, receivers) never touch the database themselves.
 */
@Singleton
class WidgetDataSource @Inject constructor(
    private val books: BookRepository,
    private val annotations: AnnotationRepository,
    private val stats: ReadingStatsRepository,
    private val goals: ReadingGoalsRepository,
    private val database: ZenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** The most recently read book; null when the library is empty or nothing was opened yet. */
    suspend fun continueReading(): ContinueReadingData? = withContext(io) {
        books.observeBooks().first()
            // Private books (ARCHITECTURE.md §21) never appear on the home screen.
            .filter { it.lastReadAt != null && !it.hidden }
            .maxByOrNull { it.lastReadAt ?: 0 }
            ?.let {
                ContinueReadingData(
                    bookId = it.id,
                    title = it.title,
                    author = it.author,
                    coverPath = it.coverPath,
                    percent = (it.progress.coerceIn(0f, 1f) * 100).toInt(),
                )
            }
    }

    suspend fun todaySummary(): TodaySummary = withContext(io) {
        val days = stats.observeDays().first()
        val today = stats.today()
        TodaySummary.of(
            todayMs = days[today]?.totalMs ?: 0,
            streakDays = ReadingStats.streak(days, today),
            goalMinutes = goals.goals.first().dailyMinutes,
        )
    }

    /** Today's quote, moved [shift] places down the day's ranking by the refresh button. */
    suspend fun dailyQuote(shift: Int): DailyQuoteData = withContext(io) {
        val day = stats.today()
        DailyQuoteData(day, shift, DailyQuotePicker.pick(quoteCandidates(), day, shift))
    }

    /**
     * Which widgets may show something new: Room table invalidations (no queries run) plus changes
     * to the daily goal. Emits nothing for the current state, only for later changes.
     */
    fun changes(): Flow<Set<WidgetKind>> = merge(
        database.invalidationTracker.createFlow(*WidgetKind.TABLES, emitInitialState = false)
            .map(WidgetKind::affectedBy),
        goals.goals.drop(1).map { setOf(WidgetKind.TODAY) },
    )

    /** Highlights and underlines with something to show (bookmarks are not quotes). */
    suspend fun quoteCandidates(): List<QuoteCandidate> = withContext(io) {
        val titles = books.observeBooks().first().filterNot { it.hidden }.associate { it.id to it.title }
        annotations.observeAll().first()
            .filter { it.type != AnnotationType.BOOKMARK }
            .mapNotNull { a ->
                val title = titles[a.bookId] ?: return@mapNotNull null
                QuoteCandidate(a.id, a.bookId, title, a.cfi, a.text, a.note)
            }
            .filter(DailyQuotePicker::isUsable)
    }

    /** Today's local date as an epoch day (device's current zone). */
    fun currentDay(): Long = stats.today()

    /** [link] with an unknown book replaced by the library. */
    suspend fun validate(link: WidgetLink): WidgetLink = when (link) {
        is WidgetLink.Book -> if (withContext(io) { books.getBook(link.bookId) } != null) link else WidgetLink.Library
        else -> link
    }
}
