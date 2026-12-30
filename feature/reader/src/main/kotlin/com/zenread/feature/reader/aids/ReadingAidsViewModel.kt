package com.zenread.feature.reader.aids

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.stats.Pace
import com.zenread.data.stats.PaceMeter
import com.zenread.data.stats.PaceRules
import com.zenread.data.stats.PaceSample
import com.zenread.data.stats.ReadingPace
import com.zenread.data.stats.ReadingPaceRepository
import com.zenread.reader.engine.BookPosition
import com.zenread.reader.engine.ReaderEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/** Reading paces known for the open book (docs/reading-aids.md §1.2). */
data class Paces(
    /** Bytes per minute, from this book or all books. */
    val bytes: Pace? = null,
    /** Pages per minute from reading statistics, from this book or all books. */
    val pages: Pace? = null,
)

/** Everything the "time left" estimate needs from this view model, in one value. */
data class PaceState(
    val paces: Paces = Paces(),
    /** The position after the last move, from `zen-reading-aids.js`. */
    val position: BookPosition? = null,
    /** Pages per byte in the current layout; null until known. */
    val pagesPerByte: Double? = null,
)

/**
 * State behind the reader's "time left": the position in bytes, how many pages a byte takes in
 * the current layout, and the reading pace, which this view model also measures while the book
 * is open ([PaceMeter], saved to [ReadingPaceRepository]).
 */
@HiltViewModel
class ReadingAidsViewModel @Inject constructor(
    private val repository: ReadingPaceRepository,
) : ViewModel() {
    private val bookId = MutableStateFlow<Long?>(null)

    private val _position = MutableStateFlow<BookPosition?>(null)

    private val sections = HashMap<Int, SectionPages>()
    private val _pagesPerByte = MutableStateFlow<Double?>(null)

    // The estimates filter and sort up to 90 days of samples: off the main thread, and only
    // when the samples changed.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val paces: Flow<Paces> = bookId.filterNotNull().flatMapLatest { id ->
        combine(repository.byteSamples, repository.pageSamples()) { bytes, pages ->
            Paces(
                bytes = ReadingPace.forBook(bytes, id, PaceRules.BYTES),
                pages = ReadingPace.forBook(pages, id, PaceRules.PAGES),
            )
        }.flowOn(Dispatchers.Default)
    }.distinctUntilChanged()

    /**
     * Paces, position and pages per byte as one value, so a page turn (which updates the
     * position a moment later) changes it once. Read only where the text is shown.
     */
    val state: StateFlow<PaceState> = combine(paces.onStart { emit(Paces()) }, _position, _pagesPerByte, ::PaceState)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PaceState())

    private val meter = PaceMeter()
    private val sessionId = UUID.randomUUID().toString()
    private var savedMs = 0L

    fun bind(id: Long) {
        bookId.value = id
    }

    /**
     * The page moved to [location] at [position]. Moves the reader did not make by reading
     * (re-layouts, read-aloud, auto reading) are not timed.
     */
    fun onPosition(position: BookPosition, location: ReaderEvent.Relocated, listening: Boolean) {
        _position.value = position
        if (location.chapterPages > 0 && position.sectionBytes > 0) {
            sections[position.index] = SectionPages(location.chapterPages, position.sectionBytes)
            _pagesPerByte.value = RemainingReading.pagesPerByte(sections.values)
        }
        val screen = if (location.chapterPages > 0) position.sectionBytes / location.chapterPages else null
        meter.onMove(SystemClock.elapsedRealtime(), position.offset, screen, counted = location.userAction && !listening)
        if (meter.durationMs - savedMs >= SAVE_EVERY_MS) save()
    }

    /** Font, margins or page size changed: pages per section are no longer valid. */
    fun onLayoutChanged() {
        sections.clear()
        _pagesPerByte.value = null
    }

    /** The reader left the page (app in background); the next interval starts fresh. */
    fun onPause() {
        meter.pause()
        save()
    }

    private fun save() {
        val id = bookId.value ?: return
        if (meter.durationMs < MIN_SAVE_MS || meter.durationMs == savedMs) return
        savedMs = meter.durationMs
        repository.record(sessionId, PaceSample(id, meter.amount, meter.durationMs, System.currentTimeMillis()))
    }

    override fun onCleared() {
        save()
    }

    private companion object {
        const val SAVE_EVERY_MS = 60_000L
        const val MIN_SAVE_MS = 60_000L
    }
}
