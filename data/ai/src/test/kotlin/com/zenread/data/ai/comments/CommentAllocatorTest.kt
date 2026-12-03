package com.zenread.data.ai.comments

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentAllocatorTest {
    @Test
    fun `model scores dominate but strong local heat still counts`() {
        val heat = CommentAllocator.mergeHeat(doubleArrayOf(0.0, 0.0, 0.8), mapOf(0 to 5))
        assertTrue(heat[0] > heat[2])
        assertTrue(heat[2] > heat[1])
    }

    @Test
    fun `allocation is long-tailed, capped and deterministic`() {
        val heat = DoubleArray(40) { if (it == 7) 10.0 else if (it == 20) 5.0 else 0.5 }
        val params = CommentAllocator.Params(perSentenceMax = 8)
        val a = CommentAllocator.allocate(heat, 30, Random(1), params)
        val b = CommentAllocator.allocate(heat, 30, Random(1), params)
        assertArrayEquals(a, b)
        assertEquals(8, a[7])
        assertTrue(a[20] in 1..8)
        // Cool sentences fall under the threshold.
        assertTrue(a.withIndex().filter { it.index != 7 && it.index != 20 }.all { it.value == 0 })
        assertTrue(a.sum() <= 30)
    }

    @Test
    fun `nothing to allocate gives nothing`() {
        assertEquals(0, CommentAllocator.allocate(doubleArrayOf(1.0, 2.0), 0, Random(1)).sum())
        assertEquals(0, CommentAllocator.allocate(DoubleArray(0), 10, Random(1)).sum())
    }

    @Test
    fun `popularity decays to a floor of one half`() {
        assertEquals(1.0, CommentAllocator.popularity(1), 1e-9)
        assertEquals(0.5, CommentAllocator.popularity(32), 1e-9)
        assertEquals(0.5, CommentAllocator.popularity(1_000), 1e-9)
    }

    @Test
    fun `chapter budget scales with length and heat and respects the cap`() {
        assertEquals(30, CommentAllocator.chapterBudget(30, 1.0, 1.0, 3_000, 60))
        assertEquals(60, CommentAllocator.chapterBudget(30, 1.0, 1.0, 6_000, 60))
        assertEquals(9, CommentAllocator.chapterBudget(30, 1.0, 1.0, 100, 60))
        assertEquals(60, CommentAllocator.chapterBudget(30, 2.0, 1.0, 6_000, 60))
    }

    @Test
    fun `chapter heat is relative to the book and clamped`() {
        assertEquals(1.0, CommentAllocator.chapterHeat(3.0, null, 2), 1e-9)
        assertEquals(2.0, CommentAllocator.chapterHeat(30.0, 1.0, 2), 1e-9)
        assertEquals(0.5 * 1.3, CommentAllocator.chapterHeat(0.1, 1.0, 5), 1e-9)
    }

    @Test
    fun `fillers land on cool sentences without comments`() {
        val heat = doubleArrayOf(5.0, 0.1, 0.2, 4.0, 0.1, 3.0)
        val counts = intArrayOf(3, 0, 0, 2, 1, 1)
        val fillers = CommentAllocator.fillers(heat, counts, Random(3))
        assertTrue(fillers.isNotEmpty())
        assertTrue(fillers.all { counts[it] == 0 && heat[it] <= 3.0 })
    }
}
