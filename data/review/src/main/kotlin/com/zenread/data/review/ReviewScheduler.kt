package com.zenread.data.review

import java.util.PriorityQueue
import kotlin.math.ln
import kotlin.math.pow

/**
 * Chooses which highlights come back today. Pure and deterministic: the same inputs on the same
 * day give the same queue, on any device. Rules (docs/daily-review.md has the reasoning):
 *
 * 1. **Excluded**: highlights marked "never", and those outside the [ReviewFilter].
 * 2. **Level** (-2..2, default 0) moves with "more" (+1) and "less" (-1). It sets
 *    - the *multiplier* `2^level` (¼, ½, 1, 2, 4), and
 *    - the *rest period* after a review: 30, 14, 7, 4 or 2 days ([restDays]).
 * 3. **Staleness**: days since the last review, capped at [MAX_STALENESS_DAYS]; a highlight that
 *    was never reviewed counts as [UNSEEN_STALENESS_DAYS] stale.
 * 4. **Weight** = multiplier × staleness. Longer forgotten and "more" highlights weigh more.
 * 5. **Order**: highlights past their rest period come first; within each group a weighted
 *    random draw without replacement (Efraimidis–Spirakis: key = ln(u) / weight, highest first),
 *    where u comes from a hash of (day, uuid) instead of a random generator. So a highlight
 *    with twice the weight is about twice as likely to be drawn, but the order is fixed for the
 *    day, and adding or deleting one highlight only moves that one.
 * 6. The first [count] are today's queue. Resting highlights fill it only when there are not
 *    enough rested ones, so a small library still gets a full review.
 */
object ReviewScheduler {
    const val DEFAULT_COUNT = 5
    const val MIN_COUNT = 3
    const val MAX_COUNT = 15

    const val MIN_LEVEL = -2
    const val MAX_LEVEL = 2

    /** How stale a never-reviewed highlight counts: as if last seen a month ago. */
    const val UNSEEN_STALENESS_DAYS = 30

    /** Beyond a year, more time does not make a highlight more due. */
    const val MAX_STALENESS_DAYS = 365

    fun clampCount(count: Int): Int = count.coerceIn(MIN_COUNT, MAX_COUNT)

    /** `2^level`: ¼ at -2, 1 at 0, 4 at +2. */
    fun multiplier(level: Int): Double = 2.0.pow(level.coerceIn(MIN_LEVEL, MAX_LEVEL))

    /** Days a highlight rests after being reviewed before it is due again. */
    fun restDays(level: Int): Int = when (level.coerceIn(MIN_LEVEL, MAX_LEVEL)) {
        2 -> 2
        1 -> 4
        0 -> 7
        -1 -> 14
        else -> 30
    }

    fun staleness(state: ReviewItemState, today: Long): Int {
        val last = state.lastShownDay ?: return UNSEEN_STALENESS_DAYS
        return (today - last).coerceIn(0, MAX_STALENESS_DAYS.toLong()).toInt()
    }

    /** Always positive, so every eligible highlight can be drawn. */
    fun weight(state: ReviewItemState, today: Long): Double =
        multiplier(state.level) * staleness(state, today).coerceAtLeast(1)

    fun isRested(state: ReviewItemState, today: Long): Boolean {
        val last = state.lastShownDay ?: return true
        return today - last >= restDays(state.level)
    }

    /**
     * Today's queue: at most [count] candidates in review order. Candidates without a state
     * entry are new ([ReviewItemState.initial]). Duplicated uuids are reviewed once.
     */
    fun pick(
        candidates: List<ReviewCandidate>,
        states: Map<String, ReviewItemState>,
        today: Long,
        count: Int,
        filter: ReviewFilter = ReviewFilter.ALL,
    ): List<ReviewCandidate> {
        if (count <= 0) return emptyList()
        // A total order (uuids are distinct after distinctBy), so keeping the best [count] in a
        // bounded heap and sorting those gives exactly the first [count] of a full sort.
        val order = compareByDescending<Ranked> { it.rested }
            .thenByDescending { it.key }
            .thenBy { it.candidate.uuid }
        // Head is the worst kept entry.
        val best = PriorityQueue(count.coerceAtMost(INITIAL_HEAP_CAPACITY), order.reversed())
        candidates.asSequence()
            .filter { it.isUsable && filter.matches(it) }
            .distinctBy { it.uuid }
            .forEach { candidate ->
                val state = states[candidate.uuid] ?: ReviewItemState.initial(candidate.uuid)
                if (state.never) return@forEach
                val ranked = Ranked(candidate, isRested(state, today), drawKey(today, candidate.uuid, weight(state, today)))
                if (best.size < count) {
                    best.add(ranked)
                } else if (order.compare(ranked, best.peek()) < 0) {
                    best.poll()
                    best.add(ranked)
                }
            }
        return best.sortedWith(order).map { it.candidate }
    }

    private class Ranked(val candidate: ReviewCandidate, val rested: Boolean, val key: Double)

    private const val INITIAL_HEAP_CAPACITY = 64

    /** The state after the reader answered [feedback] on [today]. */
    fun applyFeedback(state: ReviewItemState, feedback: ReviewFeedback, today: Long): ReviewItemState {
        val seen = state.copy(lastShownDay = today, timesShown = state.timesShown + 1)
        return when (feedback) {
            ReviewFeedback.MORE -> seen.copy(level = (state.level + 1).coerceAtMost(MAX_LEVEL))
            ReviewFeedback.LESS -> seen.copy(level = (state.level - 1).coerceAtLeast(MIN_LEVEL))
            ReviewFeedback.NEVER -> seen.copy(never = true)
            ReviewFeedback.NEXT -> seen
        }
    }

    /** Efraimidis–Spirakis key `ln(u) / w` with u in (0, 1] from the (day, uuid) hash. */
    internal fun drawKey(day: Long, uuid: String, weight: Double): Double = ln(unit(day, uuid)) / weight

    /** Uniform in (0, 1], fixed for a (day, uuid) pair. */
    internal fun unit(day: Long, uuid: String): Double {
        val bits = splitMix64(day * -0x61c8864680b583ebL + fnv1a64(uuid))
        return ((bits ushr 11) + 1).toDouble() / (1L shl 53).toDouble()
    }

    /** 64-bit FNV-1a over the UTF-16 code units; `String.hashCode` would only give 32 bits. */
    internal fun fnv1a64(text: String): Long {
        var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (c in text) {
            hash = hash xor c.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }

    /** Same mixer as the daily-quote widget (`DailyQuotePicker`). */
    internal fun splitMix64(seed: Long): Long {
        var z = seed
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
}
