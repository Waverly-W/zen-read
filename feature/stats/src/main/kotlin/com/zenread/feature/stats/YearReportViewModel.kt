package com.zenread.feature.stats

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.stats.YearReport
import com.zenread.data.stats.YearReportRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

data class YearReportUiState(
    val report: YearReport,
    /** Years that can be picked, newest first. */
    val years: List<Int>,
    val firstDayOfWeek: DayOfWeek,
)

@HiltViewModel
class YearReportViewModel @Inject constructor(
    private val repository: YearReportRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** Null until the user picks a year: the current one. */
    private val chosenYear = savedState.getStateFlow<Int?>(YEAR, null)

    /** Null while loading. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<YearReportUiState?> = chosenYear
        .flatMapLatest { chosen ->
            val year = chosen ?: repository.currentYear()
            combine(repository.observeReport(year), repository.observeYears()) { report, years ->
                YearReportUiState(report, years, WeekFields.of(Locale.getDefault()).firstDayOfWeek)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectYear(year: Int) {
        savedState[YEAR] = year
    }

    private companion object {
        const val YEAR = "year"
    }
}
