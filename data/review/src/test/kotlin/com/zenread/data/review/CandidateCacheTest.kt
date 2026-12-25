package com.zenread.data.review

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CandidateCacheTest {
    private var stored = listOf(candidate("a"))
    private var reads = 0
    private var whileReading: () -> Unit = {}
    private val cache = CandidateCache {
        reads++
        stored.also { whileReading() }
    }

    private fun candidate(uuid: String) = ReviewCandidate(
        uuid = uuid, annotationId = 1, bookId = 1, bookTitle = "", author = "", chapter = "", cfi = "",
        text = uuid, note = null, color = "", createdAt = 0, tags = emptySet(),
    )

    @Test
    fun readsOnceUntilHighlightsChange() = runTest {
        repeat(3) { assertEquals(listOf("a"), cache.get().map { it.uuid }) }
        assertEquals(1, reads)
        stored = listOf(candidate("a"), candidate("b"))
        cache.clear()
        assertEquals(listOf("a", "b"), cache.get().map { it.uuid })
        assertEquals(2, reads)
    }

    @Test
    fun aChangeWhileReadingIsNotMissed() = runTest {
        whileReading = {
            whileReading = {}
            stored = listOf(candidate("b"))
            cache.clear()
        }
        cache.get()
        assertEquals(listOf("b"), cache.get().map { it.uuid })
    }
}
