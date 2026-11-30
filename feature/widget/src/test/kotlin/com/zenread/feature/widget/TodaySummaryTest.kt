package com.zenread.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TodaySummaryTest {
    private val minute = 60_000L

    @Test
    fun noGoal() {
        val none = TodaySummary.of(todayMs = 0, streakDays = 4, goalMinutes = null)
        assertEquals(TodayStatus.NOT_STARTED, none.status)
        assertEquals(4, none.streakDays)
        assertNull(none.goalMinutes)

        val read = TodaySummary.of(todayMs = 25 * minute + 59_000, streakDays = 5, goalMinutes = null)
        assertEquals(TodayStatus.READ, read.status)
        assertEquals(25, read.minutes) // rounded down, like the Stats tab
        assertEquals(0f, read.goalFraction)
    }

    @Test
    fun underAMinuteCountsAsRead() {
        assertEquals(TodayStatus.READ, TodaySummary.of(30_000, 1, null).status)
        assertEquals(0, TodaySummary.of(30_000, 1, null).minutes)
    }

    @Test
    fun goalInProgress() {
        val s = TodaySummary.of(todayMs = 10 * minute, streakDays = 1, goalMinutes = 30)
        assertEquals(TodayStatus.GOAL_IN_PROGRESS, s.status)
        assertEquals(20, s.minutesLeft)
        assertEquals(1f / 3, s.goalFraction, 0.001f)
    }

    @Test
    fun nothingReadWithGoalIsInProgress() {
        val s = TodaySummary.of(todayMs = 0, streakDays = 0, goalMinutes = 15)
        assertEquals(TodayStatus.GOAL_IN_PROGRESS, s.status)
        assertEquals(15, s.minutesLeft)
    }

    @Test
    fun partialMinuteLeftRoundsUp() {
        val s = TodaySummary.of(todayMs = 29 * minute + 30_000, streakDays = 1, goalMinutes = 30)
        assertEquals(1, s.minutesLeft)
    }

    @Test
    fun goalMetCapsFraction() {
        val s = TodaySummary.of(todayMs = 45 * minute, streakDays = 2, goalMinutes = 30)
        assertEquals(TodayStatus.GOAL_MET, s.status)
        assertEquals(0, s.minutesLeft)
        assertEquals(1f, s.goalFraction)
    }

    @Test
    fun invalidInputsAreClamped() {
        val s = TodaySummary.of(todayMs = -5, streakDays = -1, goalMinutes = 0)
        assertEquals(0, s.minutes)
        assertEquals(0, s.streakDays)
        assertNull(s.goalMinutes)
        assertEquals(TodayStatus.NOT_STARTED, s.status)
    }
}
