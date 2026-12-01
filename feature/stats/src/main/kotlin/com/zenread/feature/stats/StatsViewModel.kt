package com.zenread.feature.stats

import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.stats.BookReading
import com.zenread.data.stats.DayTotal
import com.zenread.data.stats.GoalProgress
import com.zenread.data.stats.ReadingGoalStats
import com.zenread.data.stats.ReadingGoals
import com.zenread.data.stats.ReadingGoalsRepository
import com.zenread.data.stats.ReadingOverview
import com.zenread.data.stats.ReadingStats
import com.zenread.data.stats.ReadingStatsRepository
import com.zenread.data.stats.YearReportRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StatsUiState(
    /** Today as an epoch day in the device's zone. */
    val today: Long,
    val firstDayOfWeek: DayOfWeek,
    val days: Map<Long, DayTotal>,
    val overview: ReadingOverview,
    val books: List<BookReading>,
    val finishedBooks: Int,
    /** Progress toward the reading goals (§19). */
    val goals: GoalProgress,
) {
    val year: Int get() = LocalDate.ofEpochDay(today).year

    val isEmpty: Boolean get() = overview.totalMs <= 0 && finishedBooks == 0
}

@HiltViewModel
class StatsViewModel @Inject constructor(
    repository: ReadingStatsRepository,
    private val goalsRepository: ReadingGoalsRepository,
    reports: YearReportRepository,
) : ViewModel() {

    /** Re-checked every minute so the page rolls over at midnight while open. */
    private val today = flow {
        while (true) {
            emit(repository.today())
            delay(60_000)
        }
    }.distinctUntilChanged()

    /** Goals and the local days books were finished on. */
    private val goalInputs = combine(goalsRepository.goals, reports.observeFinishedBooks()) { goals, finishes ->
        goals to finishes.map { it.day }
    }

    /** Null while loading. */
    val state: StateFlow<StatsUiState?> = combine(
        repository.observeDays(),
        repository.observeBooks(),
        repository.observeFinishedCount(),
        today,
        goalInputs,
    ) { days, books, finished, today, (goals, finishDays) ->
        val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        StatsUiState(
            today = today,
            firstDayOfWeek = firstDayOfWeek,
            days = days,
            overview = ReadingStats.overview(days, today, firstDayOfWeek),
            books = books,
            finishedBooks = finished,
            goals = ReadingGoalStats.progress(goals, days, today, firstDayOfWeek, finishDays),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setGoals(goals: ReadingGoals) {
        viewModelScope.launch { goalsRepository.update(goals) }
    }
}
