package com.zenread.feature.reader

import android.os.SystemClock

/**
 * Decides how long "back to where I was" stays offered after a jump (progress bar, contents,
 * search hit, note…).
 *
 * The first jump of a series records where the reader was; later jumps keep that origin, so
 * dragging the progress bar several times still returns to the page the reader left. The
 * jump itself moves the page (one or more relocations), so moves are ignored until the jump
 * has landed: the first user move after it, and anything within [LANDING_MS]. After that,
 * turning a page means the reader is reading on, and the point is dropped.
 */
internal class ReturnPointTracker(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var point: ReturnPoint? = null
    private var landing = false
    private var jumpedAt = 0L

    /** Records a jump from [here]; returns the point to offer. */
    fun onJump(here: ReturnPoint?): ReturnPoint? {
        if (point == null) point = here
        landing = true
        jumpedAt = now()
        return point
    }

    /** A real page move. Returns true when it drops the return point. */
    fun onUserMove(): Boolean {
        if (point == null) return false
        if (landing || now() - jumpedAt < LANDING_MS) {
            landing = false
            return false
        }
        point = null
        return true
    }

    /** The reader went back (or chose to stay): nothing to offer until the next jump. */
    fun clear() {
        point = null
        landing = false
    }

    fun onReturn() = clear()

    companion object {
        const val LANDING_MS = 1_500L
    }
}
