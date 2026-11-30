package com.zenread.data.stats

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.DayOfWeek
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Reading goals; null means the goal is off (the default).
 *
 * @param dailyMinutes reading plus listening time per day.
 * @param yearlyBooks books finished per calendar year.
 */
data class ReadingGoals(
    val dailyMinutes: Int? = null,
    val yearlyBooks: Int? = null,
) {
    val isEmpty: Boolean get() = dailyMinutes == null && yearlyBooks == null

    companion object {
        val DAILY_PRESETS = listOf(15, 30, 60, 90)
        val YEARLY_PRESETS = listOf(6, 12, 24, 52)
        val DAILY_RANGE = 1..24 * 60
        val YEARLY_RANGE = 1..999
    }
}

private val Context.goalsDataStore: DataStore<Preferences> by preferencesDataStore(name = "stats_goals")

/** Stats tab → reading goals, in their own DataStore file `stats_goals`. */
@Singleton
class ReadingGoalsRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.goalsDataStore

    val goals: Flow<ReadingGoals> = store.data.map(GoalPreferences::read).distinctUntilChanged()

    suspend fun update(goals: ReadingGoals) {
        store.edit { GoalPreferences.write(it, goals) }
    }
}

/** Mapping between [ReadingGoals] and its DataStore keys; missing or out-of-range values mean "off". */
internal object GoalPreferences {
    private val DAILY_MINUTES = intPreferencesKey("daily_minutes")
    private val YEARLY_BOOKS = intPreferencesKey("yearly_books")

    fun read(prefs: Preferences): ReadingGoals = ReadingGoals(
        dailyMinutes = prefs.intOrNull(DAILY_MINUTES)?.takeIf { it in ReadingGoals.DAILY_RANGE },
        yearlyBooks = prefs.intOrNull(YEARLY_BOOKS)?.takeIf { it in ReadingGoals.YEARLY_RANGE },
    )

    fun write(prefs: MutablePreferences, goals: ReadingGoals) {
        prefs.putOrRemove(DAILY_MINUTES, goals.dailyMinutes?.takeIf { it in ReadingGoals.DAILY_RANGE })
        prefs.putOrRemove(YEARLY_BOOKS, goals.yearlyBooks?.takeIf { it in ReadingGoals.YEARLY_RANGE })
    }

    /** A value stored under the key with another type (by a different version) reads as missing. */
    private fun Preferences.intOrNull(key: Preferences.Key<Int>): Int? =
        asMap()[key] as? Int

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<Int>, value: Int?) {
        if (value == null) remove(key) else set(key, value)
    }
}

/**
 * Where the reader stands against [goals].
 *
 * @param week this week's days (locale's first day first); null for days still to come,
 *   otherwise whether that day met the daily goal.
 */
data class GoalProgress(
    val goals: ReadingGoals,
    val todayMs: Long,
    val week: List<Boolean?>,
    val booksThisYear: Int,
) {
    val dailyGoalMs: Long? get() = goals.dailyMinutes?.let { it * 60_000L }

    /** Today's time as a fraction of the daily goal, capped at 1; 0 without a goal. */
    val dailyFraction: Float
        get() = dailyGoalMs?.let { (todayMs.toFloat() / it).coerceIn(0f, 1f) } ?: 0f

    val daysMetThisWeek: Int get() = week.count { it == true }
}

object ReadingGoalStats {
    fun progress(
        goals: ReadingGoals,
        days: Map<Long, DayTotal>,
        today: Long,
        firstDayOfWeek: DayOfWeek,
        finishDays: Iterable<Long>,
    ): GoalProgress {
        val goalMs = goals.dailyMinutes?.let { it * 60_000L }
        val weekStart = ReadingStats.weekStart(today, firstDayOfWeek)
        val week = (weekStart until weekStart + 7).map { day ->
            if (day > today) null else goalMs != null && (days[day]?.totalMs ?: 0) >= goalMs
        }
        val year = LocalDate.ofEpochDay(today).year
        return GoalProgress(
            goals = goals,
            todayMs = days[today]?.totalMs ?: 0,
            week = week,
            booksThisYear = finishDays.count { LocalDate.ofEpochDay(it).year == year },
        )
    }
}
