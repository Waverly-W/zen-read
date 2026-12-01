package com.zenread.data.review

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
