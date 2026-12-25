package com.zenread.data.library

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressWriterTest {
    private val written = mutableListOf<ReadingPosition>()

    private fun at(book: Long, n: Int) = ReadingPosition(book, "cfi$n", n / 100f, n.toLong())

    @Test
    fun `a page turn is written at once`() = runTest {
        val writer = ProgressWriter(backgroundScope, 5_000) { written += it }
        writer.save(at(1, 1))
        runCurrent()
        assertEquals(listOf(at(1, 1)), written)
    }

    @Test
    fun `read-aloud writes the latest position once per interval`() = runTest {
        val writer = ProgressWriter(backgroundScope, 5_000) { written += it }
        // 20 s of listening at 2.5 reports a second.
        for (n in 1..50) {
            writer.saveSoon(at(1, n))
            advanceTimeBy(400)
        }
        advanceTimeBy(5_001)
        assertEquals(4, written.size)
        assertEquals(at(1, 50), written.last())
    }

    @Test
    fun `a page turn replaces the read-aloud position still waiting`() = runTest {
        val writer = ProgressWriter(backgroundScope, 5_000) { written += it }
        writer.saveSoon(at(1, 1))
        writer.save(at(1, 2))
        runCurrent()
        advanceTimeBy(10_000)
        assertEquals(listOf(at(1, 2)), written)
    }

    @Test
    fun `flush writes what waits, for every book`() = runTest {
        val writer = ProgressWriter(backgroundScope, 5_000) { written += it }
        writer.saveSoon(at(1, 1))
        writer.saveSoon(at(2, 2))
        writer.flush()
        assertEquals(listOf(at(1, 1), at(2, 2)), written)
        advanceTimeBy(10_000)
        assertEquals(2, written.size)
    }
}
