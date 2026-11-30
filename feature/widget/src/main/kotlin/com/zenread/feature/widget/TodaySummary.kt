package com.zenread.feature.widget

/** Which line the "today" widget shows under the minutes. */
enum class TodayStatus {
    /** Nothing read today and no goal: invite the reader. */
    NOT_STARTED,

    /** Some reading today, no goal set. */
    READ,

    /** A goal is set and not met yet; [TodaySummary.minutesLeft] says how far. */
    GOAL_IN_PROGRESS,

    /** Today's time reached the daily goal. */
    GOAL_MET,
}

/**
 * What the "today" widget shows; the strings come from resources.
 *
 * @param minutes reading plus listening today, rounded down like the Stats tab.
 * @param streakDays consecutive days with reading (see `ReadingStats.streak`).
 * @param goalMinutes the daily goal, null when none is set.
 */
data class TodaySummary(
    val minutes: Long,
    val streakDays: Int,
    val goalMinutes: Int?,
    val status: TodayStatus,
    /** Today's time over the goal, 0–1; 0 without a goal. */
    val goalFraction: Float,
    /** Minutes still needed for the goal; 0 when met or without a goal. */
    val minutesLeft: Long,
) {
    companion object {
        fun of(todayMs: Long, streakDays: Int, goalMinutes: Int?): TodaySummary {
            val ms = todayMs.coerceAtLeast(0)
            val minutes = ms / MINUTE
            val goal = goalMinutes?.takeIf { it > 0 }
            if (goal == null) {
                return TodaySummary(
                    minutes = minutes,
                    streakDays = streakDays.coerceAtLeast(0),
                    goalMinutes = null,
                    status = if (ms > 0) TodayStatus.READ else TodayStatus.NOT_STARTED,
                    goalFraction = 0f,
                    minutesLeft = 0,
                )
            }
            val goalMs = goal * MINUTE
            val met = ms >= goalMs
            return TodaySummary(
                minutes = minutes,
                streakDays = streakDays.coerceAtLeast(0),
                goalMinutes = goal,
                status = if (met) TodayStatus.GOAL_MET else TodayStatus.GOAL_IN_PROGRESS,
                goalFraction = (ms.toFloat() / goalMs).coerceIn(0f, 1f),
                // Rounded up: with 29.5 of 30 minutes read, "1 minute left" rather than "0".
                minutesLeft = if (met) 0 else (goalMs - ms + MINUTE - 1) / MINUTE,
            )
        }

        private const val MINUTE = 60_000L
    }
}
