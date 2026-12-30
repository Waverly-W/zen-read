package com.zenread.feature.reader.autoread

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.AutoReadPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Holds [AutoReadState] for one open book; [AutoReadEffects] moves the page. Main thread only. */
@HiltViewModel
class AutoReadViewModel @Inject constructor(
    private val preferences: AutoReadPreferencesRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(AutoReadState())
    val state: StateFlow<AutoReadState> = _state.asStateFlow()

    /** The page being shown in paged mode; kept over a pause. */
    internal var dwell: PageDwell? = null

    /** When the reader last did something, in [SystemClock.elapsedRealtime]. */
    internal var lastTouchAt = 0L
        private set

    /** A finger is on the screen: the page must not turn under it. */
    internal var fingerDown = false
        private set

    private var scrollSessions = 0L

    init {
        viewModelScope.launch {
            val speed = AutoReadSpeed.of(preferences.speed())
            _state.update { it.copy(speed = speed) }
        }
    }

    fun start() {
        onTouch()
        _state.update { it.start() }
    }

    fun toggle() {
        onTouch()
        _state.update { it.toggle() }
    }

    fun stop() {
        dwell = null
        _state.update { it.stop() }
    }

    fun faster() = setSpeed(AutoReadSpeed.faster(_state.value.speed))

    fun slower() = setSpeed(AutoReadSpeed.slower(_state.value.speed))

    private fun setSpeed(speed: Float) {
        onTouch()
        _state.update { it.atSpeed(speed) }
        viewModelScope.launch { preferences.setSpeed(speed) }
    }

    /** A tap on the page. While running it pauses and nothing else: returns true when used up. */
    fun onPageTap(): Boolean {
        if (_state.value.phase != AutoReadPhase.RUNNING) return false
        _state.update { it.pause() }
        return true
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    internal fun onTouch(down: Boolean = false) {
        fingerDown = down
        lastTouchAt = SystemClock.elapsedRealtime()
    }

    internal fun hold(hold: AutoReadHold, active: Boolean) = _state.update { it.hold(hold, active) }

    /** The app left the screen, or scrolling keeps stopping: wait for the reader. */
    internal fun pause(notice: AutoReadNotice? = null) = _state.update { it.pause(notice) }

    internal fun finish(notice: AutoReadNotice) {
        dwell = null
        _state.update { it.stop(notice) }
    }

    internal fun nextScrollSession(): Long = ++scrollSessions
}
