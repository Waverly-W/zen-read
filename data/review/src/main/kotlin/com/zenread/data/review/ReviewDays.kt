package com.zenread.data.review

import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime

/** One entry of a stored queue (pure mirror of `review_queue`). */
data class QueueEntry(val position: Int, val uuid: String, val done: Boolean)

/** Rules about a day's stored queue; pure, see [ReviewRepository] for the storage. */
object ReviewQueues {
    /**
     * The queue to store instead of [stored], or null to keep it. Once the reader has answered a
     * card the queue stays fixed for the day. Before that it follows a fresh draw ([drawn]), so a
     * changed daily count or a first highlight shows up; the draw is deterministic, so with
     * nothing changed it equals the stored queue and nothing is written.
     */
    fun reconcile(stored: List<QueueEntry>, drawn: List<String>): List<QueueEntry>? {
        if (stored.any { it.done }) return null
        if (stored.sortedBy { it.position }.map { it.uuid } == drawn) return null
        return drawn.mapIndexed { index, uuid -> QueueEntry(index, uuid, done = false) }
    }

    /** The stored queue in order, without highlights that were deleted or became private. */
    fun resolve(stored: List<QueueEntry>, candidates: Map<String, ReviewCandidate>): List<Pair<QueueEntry, ReviewCandidate>> =
        stored.sortedBy { it.position }.mapNotNull { entry -> candidates[entry.uuid]?.let { entry to it } }
}

/** Review streaks, with the same rule as the reading streak (`ReadingStats.streak`). */
object ReviewStreak {
    /**
     * Days in a row ending today on which the daily review was finished. Today not being done
     * yet does not break the streak until the day is over.
     */
    fun current(completedDays: Set<Long>, today: Long): Int {
        var day = if (today in completedDays) today else today - 1
        var count = 0
        while (day in completedDays) {
            count++
            day--
        }
        return count
    }

    fun longest(completedDays: Set<Long>): Int {
        var best = 0
        for (day in completedDays) {
            if (day - 1 in completedDays) continue // not the start of a run
            var length = 1
            while (day + length in completedDays) length++
            if (length > best) best = length
        }
        return best
    }
}

/** When the daily reminder fires. */
object ReminderTime {
    const val DEFAULT_MINUTE_OF_DAY = 8 * 60

    fun isValid(minuteOfDay: Int): Boolean = minuteOfDay in 0 until 24 * 60

    /**
     * Time from [now] to the next [minuteOfDay] (local time, DST-aware): later today, or
     * tomorrow when it has passed. Never zero, so a run at the reminder time schedules the next day.
     */
    fun millisUntilNext(now: ZonedDateTime, minuteOfDay: Int): Long {
        val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        var next = now.toLocalDate().atTime(time).atZone(now.zone)
        if (!next.isAfter(now.plusSeconds(MIN_LEAD_SECONDS))) {
            next = now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
        }
        return Duration.between(now, next).toMillis()
    }

    /** A reminder due within this time is moved to the next day (it just fired). */
    private const val MIN_LEAD_SECONDS = 60L
}
