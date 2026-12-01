package com.zenread.data.review

import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewDaysTest {
    @Test
    fun `stored queue stays once a card was answered`() {
        val stored = listOf(QueueEntry(0, "a", done = true), QueueEntry(1, "b", done = false))
        assertNull(ReviewQueues.reconcile(stored, listOf("c", "d", "e")))
    }

    @Test
    fun `unanswered queue follows the draw and is not rewritten when equal`() {
        val stored = listOf(QueueEntry(1, "b", false), QueueEntry(0, "a", false))
        assertNull(ReviewQueues.reconcile(stored, listOf("a", "b")))
        assertEquals(
            listOf(QueueEntry(0, "a", false), QueueEntry(1, "b", false), QueueEntry(2, "c", false)),
            ReviewQueues.reconcile(stored, listOf("a", "b", "c")),
        )
        assertEquals(listOf(QueueEntry(0, "x", false)), ReviewQueues.reconcile(emptyList(), listOf("x")))
    }

    @Test
    fun `resolve keeps order and drops deleted highlights`() {
        val a = ReviewCandidate("a", 1, 1, "B", "", "", "", "t", null, "F6C945", 0)
        val stored = listOf(QueueEntry(1, "a", true), QueueEntry(0, "gone", false))
        assertEquals(listOf(QueueEntry(1, "a", true) to a), ReviewQueues.resolve(stored, mapOf("a" to a)))
    }

    @Test
    fun `streak counts back from today or yesterday`() {
        assertEquals(0, ReviewStreak.current(emptySet(), 10))
        assertEquals(3, ReviewStreak.current(setOf(8, 9, 10), 10))
        assertEquals(2, ReviewStreak.current(setOf(8, 9), 10)) // today not done yet
        assertEquals(0, ReviewStreak.current(setOf(7, 8), 10))
        assertEquals(3, ReviewStreak.longest(setOf(1, 2, 3, 5, 6)))
    }

    @Test
    fun `settings fall back to defaults for invalid values`() {
        val prefs = mutablePreferencesOf(ReviewPreferences.DAILY_COUNT to 99)
        assertEquals(ReviewSettings(), ReviewPreferences.read(prefs))
        prefs[ReviewPreferences.DAILY_COUNT] = 10
        assertEquals(ReviewSettings(10), ReviewPreferences.read(prefs))
        assertEquals(ReviewSettings(), ReviewPreferences.read(mutablePreferencesOf()))
    }
}
