package com.zenread.feature.settings.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.UpdateCheckRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a manual check stands, for the About row. */
enum class ManualCheck { IDLE, CHECKING, UP_TO_DATE, FAILED }

data class UpdateUiState(
    /** A newer release to offer; the dialog is shown while this is set. */
    val offer: AppRelease? = null,
    val manual: ManualCheck = ManualCheck.IDLE,
)

/**
 * Checks for a newer release: on demand from Settings › About, and on its own once a day when
 * the app starts. Automatic checks stay silent unless they find an update.
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val checker: UpdateChecker,
    private val repository: UpdateCheckRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    val currentVersion: String get() = checker.currentVersion

    private var autoChecked = false

    /** Checks unless today's automatic check already succeeded. */
    fun autoCheckIfDue() {
        if (autoChecked) return
        autoChecked = true
        viewModelScope.launch {
            val today = LocalDate.now().toString()
            if (repository.lastAutoCheckDay() == today) return@launch
            val result = checker.check()
            // A failed check (offline, say) is retried the next time the app starts today.
            if (result != UpdateCheckResult.Failed) repository.setLastAutoCheckDay(today)
            if (result is UpdateCheckResult.Available) _state.update { it.copy(offer = result.release) }
        }
    }

    fun checkNow() {
        if (_state.value.manual == ManualCheck.CHECKING) return
        _state.update { it.copy(manual = ManualCheck.CHECKING) }
        viewModelScope.launch {
            val manual = when (val result = checker.check()) {
                is UpdateCheckResult.Available -> {
                    _state.update { it.copy(offer = result.release) }
                    ManualCheck.IDLE
                }
                is UpdateCheckResult.UpToDate -> ManualCheck.UP_TO_DATE
                UpdateCheckResult.Failed -> ManualCheck.FAILED
            }
            _state.update { it.copy(manual = manual) }
        }
    }

    fun dismissOffer() {
        _state.update { it.copy(offer = null) }
    }
}
