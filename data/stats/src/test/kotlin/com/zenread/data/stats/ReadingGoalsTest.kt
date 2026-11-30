package com.zenread.data.stats

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingGoalsTest {
    @Test
    fun emptyStoreHasNoGoals() {
        val goals = GoalPreferences.read(emptyPreferences())
        assertEquals(ReadingGoals(), goals)
        assertTrue(goals.isEmpty)
    }

    @Test
    fun goalsRoundTrip() {
        val variants = listOf(null, 1, 30, 24 * 60).flatMap { daily ->
            listOf(null, 1, 12, 999).map { yearly -> ReadingGoals(daily, yearly) }
        }
        variants.forEach { goals ->
            val prefs = mutablePreferencesOf()
            GoalPreferences.write(prefs, goals)
            assertEquals(goals, GoalPreferences.read(prefs))
        }
    }

    @Test
    fun storedKeysAreStableAndClearingRemovesThem() {
        val prefs = mutablePreferencesOf()
        GoalPreferences.write(prefs, ReadingGoals(dailyMinutes = 30, yearlyBooks = 12))
        assertEquals(30, prefs[intPreferencesKey("daily_minutes")])
        assertEquals(12, prefs[intPreferencesKey("yearly_books")])

        GoalPreferences.write(prefs, ReadingGoals(yearlyBooks = 12))
        assertNull(prefs[intPreferencesKey("daily_minutes")])
        assertEquals(12, prefs[intPreferencesKey("yearly_books")])
    }

    @Test
    fun outOfRangeOrMistypedValuesMeanOff() {
        val prefs = mutablePreferencesOf(
            intPreferencesKey("daily_minutes") to 0,
            intPreferencesKey("yearly_books") to 5000,
        )
        assertEquals(ReadingGoals(), GoalPreferences.read(prefs))
        assertEquals(ReadingGoals(), GoalPreferences.read(mutablePreferencesOf(intPreferencesKey("daily_minutes") to -5)))
        assertEquals(
            ReadingGoals(),
            GoalPreferences.read(mutablePreferencesOf(stringPreferencesKey("daily_minutes") to "30")),
        )

        val written = mutablePreferencesOf()
        GoalPreferences.write(written, ReadingGoals(dailyMinutes = 0, yearlyBooks = -1))
        assertTrue(written.asMap().isEmpty())
    }

    @Test
    fun progressCountsDaysMetThisWeek() {
        val today = LocalDate.of(2026, 11, 27).toEpochDay() // a Friday
        val days = mapOf(
            today to DayTotal(today, readMs = 10 * MINUTE),
            today - 1 to DayTotal(today - 1, readMs = 20 * MINUTE, listenMs = 15 * MINUTE),
            today - 2 to DayTotal(today - 2, readMs = 29 * MINUTE),
            today - 4 to DayTotal(today - 4, listenMs = 30 * MINUTE), // Monday; listening counts
            today - 5 to DayTotal(today - 5, readMs = 90 * MINUTE), // Sunday, last week for a Monday start
        )
        val finishDays = listOf(
            LocalDate.of(2026, 1, 3).toEpochDay(),
            LocalDate.of(2026, 11, 2).toEpochDay(),
            LocalDate.of(2025, 12, 31).toEpochDay(),
        )
        val progress = ReadingGoalStats.progress(ReadingGoals(30, 12), days, today, DayOfWeek.MONDAY, finishDays)
        assertEquals(listOf(true, false, false, true, false, null, null), progress.week)
        assertEquals(2, progress.daysMetThisWeek)
        assertEquals(10 * MINUTE, progress.todayMs)
        assertEquals(1f / 3, progress.dailyFraction, 1e-4f)
        assertEquals(2, progress.booksThisYear)

        val sundayWeek = ReadingGoalStats.progress(ReadingGoals(30), days, today, DayOfWeek.SUNDAY, emptyList())
        assertEquals(listOf(true, true, false, false, true, false, null), sundayWeek.week)
    }

    @Test
    fun progressWithoutDailyGoal() {
        val today = LocalDate.of(2026, 11, 27).toEpochDay()
        val progress = ReadingGoalStats.progress(
            ReadingGoals(),
            mapOf(today to DayTotal(today, readMs = 99 * MINUTE)),
            today,
            DayOfWeek.MONDAY,
            emptyList(),
        )
        assertEquals(0, progress.daysMetThisWeek)
        assertEquals(0f, progress.dailyFraction)
        assertFalse(progress.week.any { it == true })
    }

    @Test
    fun dailyFractionIsCapped() {
        val progress = GoalProgress(ReadingGoals(dailyMinutes = 15), todayMs = 60 * MINUTE, week = emptyList(), booksThisYear = 0)
        assertEquals(1f, progress.dailyFraction)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
