package com.zenread.data.review

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ReviewCard(val candidate: ReviewCandidate, val done: Boolean)

/** Today's review for one filter. */
data class ReviewSession(
    val day: Long,
    val filter: ReviewFilter,
    /** Today's cards in order; answered ones have [ReviewCard.done]. */
    val cards: List<ReviewCard>,
    /** False when there is nothing to review at all (no highlights, or all "never"). */
    val hasHighlights: Boolean,
    /** Daily-review streak in days, see [ReviewStreak.current]. */
    val streak: Int,
    /** The daily review (not a theme) was finished today. */
    val dailyDoneToday: Boolean,
) {
    val total: Int get() = cards.size
    val doneCount: Int get() = cards.count { it.done }
    val remaining: Int get() = total - doneCount
    val finished: Boolean get() = cards.isNotEmpty() && remaining == 0
}

/** Lets [ReviewRepository.undo] put back what [ReviewRepository.answer] changed. */
data class ReviewUndo(
    val filter: ReviewFilter,
    val day: Long,
    val uuid: String,
    /** State before the answer; null when the highlight had no row yet. */
    val previous: ReviewItemState?,
    /** The answer finished the daily review and recorded the day. */
    val completedDay: Boolean,
)

data class BookTheme(val bookId: Long, val title: String, val author: String, val count: Int)

data class ColorTheme(val color: String, val count: Int)

data class TagTheme(val tag: String, val count: Int)

/** What a theme review can be narrowed to. */
data class ReviewThemes(val books: List<BookTheme>, val colors: List<ColorTheme>, val tags: List<TagTheme> = emptyList())

/**
 * The daily review: today's queue (drawn by [ReviewScheduler], stored in `review.db` so it is
 * the same every time the page opens that day), the reader's answers and the streak.
 */
@Singleton
class ReviewRepository @Inject constructor(
    private val source: ReviewSource,
    private val dao: ReviewDao,
    private val settings: ReviewSettingsRepository,
) {
    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Serializes queue draws, so two screens opening at once do not both write a queue. */
    private val mutex = Mutex()

    /** Local date as an epoch day, in the device's current zone. */
    fun today(): Long = LocalDate.now().toEpochDay()

    /** Today's session for [filter], again whenever highlights, settings or answers change. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun observeSession(filter: ReviewFilter): Flow<ReviewSession> = flow {
        val highlights = CandidateCache(source::candidates)
        val sessions = combine(
            // A burst of highlight edits (typing a note, a sync) reloads once; the first load
            // and the reader's own answers are not delayed.
            merge(source.changes().onEach { highlights.clear() }.debounce(CHANGE_DEBOUNCE_MS), refreshes).onStart { emit(Unit) },
            settings.settings.map { it.dailyCount }.distinctUntilChanged(),
            dao.observeCompletedDays(),
        ) { _, count, days -> count to days.toSet() }
            .mapLatest { (count, days) -> load(highlights, filter, count, days) }
        emitAll(sessions)
    }.flowOn(Dispatchers.Default)

    private suspend fun load(
        highlights: CandidateCache,
        filter: ReviewFilter,
        count: Int,
        completedDays: Set<Long>,
    ): ReviewSession = mutex.withLock {
        val day = today()
        val candidates = highlights.get()
        val byUuid = candidates.associateBy { it.uuid }
        val states = dao.items().associate { it.uuid to it.asState() }
        val drawn = ReviewScheduler.pick(candidates, states, day, ReviewScheduler.clampCount(count), filter).map { it.uuid }

        val key = filter.key
        var stored = dao.queue(day, key).map { QueueEntry(it.position, it.uuid, it.done) }
        ReviewQueues.reconcile(stored, drawn)?.let { fresh ->
            dao.deleteQueuesBefore(day - 1)
            dao.replaceQueue(day, key, fresh.map { ReviewQueueEntity(day, key, it.position, it.uuid, it.done) })
            stored = fresh
        }
        val cards = ReviewQueues.resolve(stored, byUuid).map { (entry, candidate) -> ReviewCard(candidate, entry.done) }
        val reviewable = candidates.any { filter.matches(it) && states[it.uuid]?.never != true }
        ReviewSession(
            day = day,
            filter = filter,
            cards = cards,
            hasHighlights = reviewable || cards.isNotEmpty(),
            streak = ReviewStreak.current(completedDays, day),
            dailyDoneToday = day in completedDays,
        )
    }

    /** Records the reader's answer on today's card [uuid] and returns how to undo it. */
    suspend fun answer(filter: ReviewFilter, uuid: String, feedback: ReviewFeedback): ReviewUndo {
        val undo = mutex.withLock {
            val day = today()
            val key = filter.key
            val previous = dao.item(uuid)?.asState()
            val next = ReviewScheduler.applyFeedback(previous ?: ReviewItemState.initial(uuid), feedback, day)
            dao.upsertItem(next.asEntity(System.currentTimeMillis()))
            dao.setDone(day, key, uuid, true)
            val queue = dao.queue(day, key)
            // Cards of deleted highlights are not shown, so they do not hold back the completion.
            val live = source.live(queue.map { it.uuid })
            val finished = queue.filter { it.uuid in live }.all { it.done }
            var completed = false
            if (filter.isAll && finished) {
                dao.insertDay(ReviewDayEntity(day, System.currentTimeMillis(), queue.size))
                completed = true
            }
            ReviewUndo(filter, day, uuid, previous, completed)
        }
        refreshes.tryEmit(Unit)
        return undo
    }

    suspend fun undo(undo: ReviewUndo) {
        mutex.withLock {
            val previous = undo.previous
            if (previous == null) dao.deleteItem(undo.uuid) else dao.upsertItem(previous.asEntity(System.currentTimeMillis()))
            dao.setDone(undo.day, undo.filter.key, undo.uuid, false)
            if (undo.completedDay) dao.deleteDay(undo.day)
        }
        refreshes.tryEmit(Unit)
    }

    /** Books and colors that have reviewable highlights, most highlights first. */
    suspend fun themes(): ReviewThemes {
        val never = dao.items().filter { it.never }.mapTo(HashSet()) { it.uuid }
        val usable = source.candidates().filter { it.uuid !in never }
        val books = usable.groupBy { it.bookId }.map { (id, list) ->
            BookTheme(id, list.first().bookTitle, list.first().author, list.size)
        }.sortedWith(compareByDescending<BookTheme> { it.count }.thenBy { it.title })
        val colors = usable.groupBy { it.color.uppercase() }.map { (color, list) -> ColorTheme(color, list.size) }
            .sortedByDescending { it.count }
        // Tags compare ignoring case (they do in the database too); show the first spelling seen.
        val tags = usable.flatMap { c -> c.tags.distinctBy { it.lowercase() } }.groupBy { it.lowercase() }
            .map { (_, names) -> TagTheme(names.first(), names.size) }
            .sortedWith(compareByDescending<TagTheme> { it.count }.thenBy { it.tag.lowercase() })
        return ReviewThemes(books, colors, tags)
    }

    fun observeNeverCount(): Flow<Int> = dao.observeNeverCount()

    /** Lets every "never" highlight come back. */
    suspend fun restoreNever() {
        dao.clearNever(System.currentTimeMillis())
        refreshes.tryEmit(Unit)
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 300L
    }
}
