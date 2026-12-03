package com.zenread.feature.reader.comments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.ai.comments.BudgetPacer
import com.zenread.data.ai.comments.CommentEntity
import com.zenread.data.ai.comments.CommentTarget
import com.zenread.data.ai.comments.CommentsRepository
import com.zenread.data.ai.comments.ParagraphCount
import com.zenread.data.ai.settings.AiSettingsRepository
import com.zenread.data.stats.ReadingStatsRepository
import com.zenread.reader.engine.CommentBubble
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Bubbles to show for one spine section. */
data class SectionBubbles(val section: Int, val bubbles: List<CommentBubble>)

/** Comments of the tapped paragraph, grouped by sentence. */
data class CommentThread(val sentence: String, val comments: List<CommentEntity>)

/** The open comment sheet. */
data class CommentSheet(val paragraphCfi: String, val threads: List<CommentThread>)

/**
 * The reader side of AI comments (docs/ai-comments.md §12): which bubbles the page shows, the
 * comment sheet, and asking for generation as the reader moves through the book.
 */
@HiltViewModel
class ReaderCommentsViewModel @Inject constructor(
    private val repository: CommentsRepository,
    aiSettings: AiSettingsRepository,
    private val stats: ReadingStatsRepository,
) : ViewModel() {
    private val book = MutableStateFlow<Book?>(null)
    private val section = MutableStateFlow<Int?>(null)
    private val openCfi = MutableStateFlow<String?>(null)
    private var lastScheduled: Pair<Long, Int>? = null

    /** Comments are on globally and for this book. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val active: StateFlow<Boolean> = book.flatMapLatest { current ->
        if (current == null || current.format == BookFormat.CBZ) return@flatMapLatest flowOf(false)
        combine(aiSettings.settings, repository.observeBook(current.fileHash)) { ai, row ->
            ai.comments.enabled && row?.enabled == true
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    @OptIn(ExperimentalCoroutinesApi::class)
    val bubbles: StateFlow<SectionBubbles?> = combine(book, section, active) { b, s, on -> Triple(b, s, on) }
        .flatMapLatest { (b, s, on) ->
            if (b == null || s == null || !on) return@flatMapLatest flowOf(null)
            repository.observeCounts(b.fileHash, s).map { counts -> SectionBubbles(s, bubblesOf(counts)) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val sheet: StateFlow<CommentSheet?> = combine(book, section, openCfi) { b, s, cfi -> Triple(b, s, cfi) }
        .flatMapLatest { (b, s, cfi) ->
            if (b == null || s == null || cfi == null) return@flatMapLatest flowOf(null)
            repository.observeSection(b.fileHash, s).map { all ->
                val threads = all.filter { it.paragraphCfi == cfi }
                    .groupBy { it.start }
                    .toSortedMap()
                    .values
                    .map { list -> CommentThread(list.first().sentence, list.sortedByDescending { it.likes }) }
                CommentSheet(cfi, threads)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun bind(current: Book) {
        if (book.value?.id != current.id) {
            book.value = current
            section.value = null
            openCfi.value = null
        }
    }

    /** [spineIndex] is 0-based; [sectionCount] the book's spine length. */
    fun onLocation(spineIndex: Int, sectionCount: Int) {
        if (spineIndex < 0) return
        if (section.value != spineIndex) {
            section.value = spineIndex
            openCfi.value = null
        }
        val current = book.value ?: return
        if (!active.value || lastScheduled == current.id to spineIndex) return
        lastScheduled = current.id to spineIndex
        viewModelScope.launch {
            repository.onReading(
                target = CommentTarget(current.id, current.fileHash, current.filePath, current.format, current.title, current.author),
                section = spineIndex,
                sectionCount = sectionCount,
                expectedChapters = expectedChapters(current.fileHash),
            )
        }
    }

    fun open(paragraphCfi: String) {
        openCfi.value = paragraphCfi
    }

    fun close() {
        openCfi.value = null
    }

    fun toggleLike(comment: CommentEntity) {
        viewModelScope.launch { repository.setLiked(comment.id, !comment.liked) }
    }

    fun hide(comment: CommentEntity) {
        viewModelScope.launch { repository.hide(comment.id) }
    }

    /** §9.2: chapters still likely to be read today, from the last 14 days of reading time. */
    private suspend fun expectedChapters(fileHash: String): Double? {
        val days = stats.observeDays().first()
        val today = stats.today()
        val average = (1..14L).sumOf { days[today - it]?.totalMs ?: 0L } / 14.0 / 60_000.0
        val todayMinutes = (days[today]?.totalMs ?: 0L) / 60_000.0
        return BudgetPacer.expectedChapters(
            averageDailyMinutes = average.takeIf { it > 0 },
            minutesToday = todayMinutes,
            averageChapterChars = repository.averageChapterChars(fileHash),
        )
    }

    internal companion object {
        /** A paragraph is "hot" with at least this many comments and in the section's top fifth. */
        const val HOT_MIN = 5

        fun bubblesOf(counts: List<ParagraphCount>): List<CommentBubble> {
            if (counts.isEmpty()) return emptyList()
            val sorted = counts.map { it.count }.sortedDescending()
            val topFifth = sorted[(sorted.size / 5).coerceAtMost(sorted.lastIndex)]
            return counts.filter { it.paragraphCfi.isNotEmpty() }.map {
                CommentBubble(it.paragraphCfi, it.count, hot = it.count >= HOT_MIN && it.count >= topFifth)
            }
        }
    }
}
