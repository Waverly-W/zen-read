package com.zenread.data.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where a book was read to, and when. */
internal data class ReadingPosition(val bookId: Long, val location: String, val progress: Float, val readAt: Long)

/**
 * Writes reading positions in the order they were reported, the latest one per book.
 *
 * Every write to `books` makes Room re-run each observed query on that table: the shelf, the
 * notes index, the statistics. Page turns are rare enough for that ([save]). Read-aloud reports
 * its cursor about twice a second for hours, so those positions are written at most every
 * [intervalMillis] ([saveSoon]); the last one is always written, by a timer or by the next
 * [save] or [flush].
 */
internal class ProgressWriter(
    private val scope: CoroutineScope,
    private val intervalMillis: Long,
    private val write: suspend (ReadingPosition) -> Unit,
) {
    private val pending = LinkedHashMap<Long, ReadingPosition>()
    private val writing = Mutex()
    private var timer: Job? = null

    /** Writes [position] now, replacing one of the same book that still waits. */
    fun save(position: ReadingPosition) {
        put(position)
        scope.launch { writePending() }
    }

    /** Writes [position], or a later one of the same book, within [intervalMillis]. */
    fun saveSoon(position: ReadingPosition) = synchronized(pending) {
        put(position)
        if (timer == null) {
            timer = scope.launch {
                delay(intervalMillis)
                // A position reported from here on starts a new timer: flush may already be past it.
                synchronized(pending) { timer = null }
                writePending()
            }
        }
    }

    /**
     * Returns once every position reported so far is in the database. The writing itself belongs to
     * [scope]: a caller cancelled halfway (its screen closed) must not take a position with it.
     */
    suspend fun flush() = scope.launch { writePending() }.join()

    private suspend fun writePending() = writing.withLock {
        while (true) write(take() ?: break)
    }

    private fun put(position: ReadingPosition) = synchronized(pending) {
        pending[position.bookId] = position
    }

    private fun take(): ReadingPosition? = synchronized(pending) {
        pending.keys.firstOrNull()?.let(pending::remove)
    }
}
