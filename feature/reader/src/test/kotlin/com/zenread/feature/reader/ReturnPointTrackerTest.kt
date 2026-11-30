package com.zenread.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnPointTrackerTest {
    private var clock = 0L
    private val tracker = ReturnPointTracker { clock }
    private val start = ReturnPoint("epubcfi(/6/2!/4/2)", 0.1f)
    private val elsewhere = ReturnPoint("epubcfi(/6/20!/4/2)", 0.7f)

    @Test
    fun `later jumps keep the first origin`() {
        assertEquals(start, tracker.onJump(start))
        clock += 5_000
        assertEquals(start, tracker.onJump(elsewhere))
    }

    @Test
    fun `the landing of a jump does not drop the point`() {
        tracker.onJump(start)
        // A slow jump: its relocation arrives after the landing window.
        clock += 3_000
        assertFalse(tracker.onUserMove())
        // Reading on afterwards drops it.
        clock += 3_000
        assertTrue(tracker.onUserMove())
        assertFalse(tracker.onUserMove())
    }

    @Test
    fun `moves within the landing window are part of the jump`() {
        tracker.onJump(start)
        assertFalse(tracker.onUserMove())
        clock += 500
        assertFalse(tracker.onUserMove())
        clock += ReturnPointTracker.LANDING_MS
        assertTrue(tracker.onUserMove())
    }

    @Test
    fun `after returning, a new jump records a new origin`() {
        tracker.onJump(start)
        tracker.onReturn()
        assertFalse(tracker.onUserMove())
        assertEquals(elsewhere, tracker.onJump(elsewhere))
    }

    @Test
    fun `a jump before the first page is known offers nothing`() {
        assertNull(tracker.onJump(null))
        assertEquals(start, tracker.onJump(start))
    }
}
