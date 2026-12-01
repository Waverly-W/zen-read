package com.zenread.data.stats

/**
 * One stretch of reading: [amount] units (book bytes, or pages) in [durationMs] of reading time,
 * ending at [endedAt] (UTC millis). See docs/reading-aids.md §1.2.
 */
data class PaceSample(
    val bookId: Long,
    val amount: Double,
    val durationMs: Long,
    val endedAt: Long,
) {
    val perMinute: Double get() = if (durationMs > 0) amount / (durationMs / 60_000.0) else 0.0
}

/** A reading pace in units per minute; [fromBook] is false when it came from all books. */
data class Pace(val perMinute: Double, val fromBook: Boolean)

/**
 * Which samples count and how much is enough.
 *
 * @param minSampleMs shorter stretches say little (a glance, a jump and back).
 * @param minRate / [maxRate] sane units per minute; outside it the stretch was skimming,
 *   jumping around or leaving the book open.
 * @param minTotalMs reading time the kept samples must add up to.
 * @param maxSamples only the newest samples count, so the pace follows the reader.
 */
data class PaceRules(
    val minSampleMs: Long,
    val minRate: Double,
    val maxRate: Double,
    val minTotalMs: Long,
    val maxSamples: Int,
) {
    companion object {
        /**
         * foliate-js section bytes (markup included). Text is about 1–3 bytes per character
         * plus markup; 100–40 000 bytes a minute covers slow CJK to very fast Latin reading.
         */
        val BYTES = PaceRules(
            minSampleMs = 60_000,
            minRate = 100.0,
            maxRate = 40_000.0,
            minTotalMs = 5 * 60_000,
            maxSamples = 20,
        )

        /** Pages (screens) turned, from reading statistics (§14). */
        val PAGES = PaceRules(
            minSampleMs = 60_000,
            minRate = 0.1,
            maxRate = 20.0,
            minTotalMs = 10 * 60_000,
            maxSamples = 30,
        )
    }
}

/** Robust reading pace from recent stretches. Pure; see docs/reading-aids.md §1.2. */
object ReadingPace {
    /** Stretches whose pace is further than this factor from the median are outliers. */
    const val OUTLIER_FACTOR = 2.5

    /**
     * The pace for [bookId]: from its own samples when they are enough, else from all books,
     * else null.
     */
    fun forBook(samples: List<PaceSample>, bookId: Long, rules: PaceRules): Pace? =
        estimate(samples.filter { it.bookId == bookId }, rules)?.let { Pace(it, fromBook = true) }
            ?: estimate(samples, rules)?.let { Pace(it, fromBook = false) }

    /**
     * Units per minute over the newest [PaceRules.maxSamples] usable samples: drops short
     * stretches and impossible rates, then those far from the median rate, and divides the
     * total amount by the total time (so longer stretches weigh more). Null when the kept
     * samples add up to less than [PaceRules.minTotalMs].
     */
    fun estimate(samples: List<PaceSample>, rules: PaceRules): Double? {
        val usable = samples
            .filter { it.durationMs >= rules.minSampleMs && it.amount > 0 && it.perMinute in rules.minRate..rules.maxRate }
            .sortedByDescending { it.endedAt }
            .take(rules.maxSamples)
        if (usable.isEmpty()) return null
        val median = median(usable.map { it.perMinute })
        val kept = usable.filter { it.perMinute in median / OUTLIER_FACTOR..median * OUTLIER_FACTOR }
        val totalMs = kept.sumOf { it.durationMs }
        if (totalMs < rules.minTotalMs) return null
        return kept.sumOf { it.amount } / (totalMs / 60_000.0)
    }

    internal fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}

/**
 * Measures the reading pace of the open book from page moves, in book bytes (positions from
 * foliate-js section sizes), independent of font size and page layout.
 *
 * Each interval between two counted moves is one page read: it counts when it lasted between
 * [minGapMs] and [maxGapMs] and moved forward by at most [maxStep] (a jump, going back or a long
 * pause does not count; the next interval starts from the new position). Not thread-safe.
 */
class PaceMeter(
    private val minGapMs: Long = 1_000,
    private val maxGapMs: Long = 5 * 60_000,
) {
    var amount: Double = 0.0
        private set
    var durationMs: Long = 0
        private set

    private var lastPosition: Double? = null
    private var lastAt: Long = 0

    /**
     * The reader is now at [position] (bytes from the start of the book). [counted] is false
     * for moves the reader did not make by reading: re-layouts, read-aloud, background.
     * [screen] is about how many bytes one page shows, when known.
     */
    fun onMove(nowMs: Long, position: Double, screen: Double?, counted: Boolean) {
        val previous = lastPosition
        if (counted && previous != null) {
            val gap = nowMs - lastAt
            val step = position - previous
            val maxStep = maxOf(3 * (screen ?: 0.0), MIN_MAX_STEP)
            if (gap in minGapMs..maxGapMs && step > 0 && step <= maxStep) {
                amount += step
                durationMs += gap
            }
        }
        lastPosition = position
        lastAt = nowMs
    }

    /** Forget the last position, e.g. after the reader stopped reading for a while. */
    fun pause() {
        lastPosition = null
    }

    private companion object {
        /** Even with tiny pages, allow a screenful of dense text. */
        const val MIN_MAX_STEP = 6_000.0
    }
}
