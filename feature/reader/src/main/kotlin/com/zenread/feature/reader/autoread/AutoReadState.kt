package com.zenread.feature.reader.autoread

import java.util.Locale
import kotlin.math.abs

enum class AutoReadPhase { OFF, RUNNING, PAUSED }

/** How the page moves by itself: turned a page at a time, or scrolled by foliate-js. */
enum class AutoReadMode { PAGED, SCROLL }

/** Something in front of the page. The page waits, and goes on by itself once it is gone. */
enum class AutoReadHold {
    /** The menu, a sheet, a dialog, a selection: anything the app shows. */
    OVERLAY,

    /** A footnote popup, which foliate-js draws inside the page. */
    FOOTNOTE,
}

/** Why auto reading ended or paused by itself. */
enum class AutoReadNotice { END, IDLE, UNSUPPORTED }

/** Speeds offered; 1 is about 300 Chinese characters or 200 words a minute. */
object AutoReadSpeed {
    val STEPS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f)
    const val DEFAULT = 1f

    /** The step closest to a stored [speed]; [DEFAULT] when there is none. */
    fun of(speed: Float?): Float =
        if (speed == null || !speed.isFinite()) DEFAULT else STEPS.minBy { abs(it - speed) }

    fun faster(speed: Float): Float = STEPS.firstOrNull { it > speed } ?: STEPS.last()

    fun slower(speed: Float): Float = STEPS.lastOrNull { it < speed } ?: STEPS.first()

    fun label(speed: Float): String =
        String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"
}

/**
 * Auto reading's state machine (docs/auto-read.md). Pure: every event returns the next state.
 *
 * Pausing is the reader's choice (or being away) and lasts until they resume. A hold is only
 * something in front of the page, and ends with it.
 */
data class AutoReadState(
    val phase: AutoReadPhase = AutoReadPhase.OFF,
    val speed: Float = AutoReadSpeed.DEFAULT,
    val holds: Set<AutoReadHold> = emptySet(),
    val notice: AutoReadNotice? = null,
    /** Grows whenever the controls should be shown again for a moment. */
    val reveals: Int = 0,
) {
    /** The page should be moving right now. */
    val moving: Boolean get() = phase == AutoReadPhase.RUNNING && holds.isEmpty()

    /** Starts, or resumes after a pause. */
    fun start() = copy(phase = AutoReadPhase.RUNNING, notice = null, reveals = reveals + 1)

    fun pause(notice: AutoReadNotice? = null) =
        if (phase == AutoReadPhase.RUNNING) leaveRunning(AutoReadPhase.PAUSED, notice) else this

    fun toggle() = when (phase) {
        AutoReadPhase.OFF -> this
        AutoReadPhase.RUNNING -> pause()
        AutoReadPhase.PAUSED -> start()
    }

    fun stop(notice: AutoReadNotice? = null) =
        if (phase == AutoReadPhase.OFF) this else leaveRunning(AutoReadPhase.OFF, notice)

    fun hold(hold: AutoReadHold, active: Boolean): AutoReadState = when {
        active == (hold in holds) -> this
        active -> copy(holds = holds + hold)
        else -> copy(holds = holds - hold)
    }

    fun atSpeed(next: Float) = copy(speed = next, reveals = reveals + 1)

    // Footnotes are only looked for while running.
    private fun leaveRunning(next: AutoReadPhase, notice: AutoReadNotice?) =
        copy(phase = next, notice = notice, holds = holds - AutoReadHold.FOOTNOTE)
}

/** Auto reading pauses when nobody touched the screen for this long: they may have fallen asleep. */
const val AUTO_READ_IDLE_MS = 30 * 60_000L

/** Decides when to give up restarting foliate-js's scrolling after it stopped by itself. */
class ScrollRetry {
    private var failures = 0

    /** It scrolled at least once, so the page does support it. */
    var everRan = false
        private set

    /** A run ended after [ranMs]; null when it did not start at all. False: give up. */
    fun again(ranMs: Long?): Boolean {
        if (ranMs != null) everRan = true
        failures = if (ranMs != null && ranMs >= STABLE_MS) 0 else failures + 1
        return failures < MAX_FAILURES
    }

    companion object {
        const val MAX_FAILURES = 12
        const val STABLE_MS = 2_000L
    }
}
