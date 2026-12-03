package com.zenread.data.ai.comments

import kotlin.math.floor

/**
 * Daily budget and pacing (docs/ai-comments.md §9). Pure. Spreads what is left of today's
 * allowance over the chapters the reader is expected to read, so a long session thins comments
 * out instead of running dry; the last [RESERVE_SHARE] keeps a few comments per chapter.
 */
object BudgetPacer {
    const val RESERVE_SHARE = 0.10
    const val FALLBACK_COMMENTS = 3
    /**
     * Hard token cap per allowed comment, in [weightedTokens]. Only a guard against runaway
     * chapters or models: a long chapter is split into windows that each resend the shared prefix,
     * so real use is around 1000 raw tokens per comment, most of it cached.
     */
    const val TOKENS_PER_COMMENT_CAP = 1_500

    /** Share of a cached input token counted against the cap; providers bill them at 10–25%. */
    const val CACHED_WEIGHT = 0.25
    const val DEFAULT_CHAPTERS = 5.0
    const val DEFAULT_CHARS_PER_MINUTE = 400.0

    sealed interface Plan {
        /** Normal generation, at most [cap] comments for this chapter. */
        data class Full(val cap: Int) : Plan

        /** Reserve only: [FALLBACK_COMMENTS] comments from one small call. */
        data object Fallback : Plan

        /** Nothing more today. */
        data object Stop : Plan
    }

    /** Tokens counted against the cap: [input] includes [cached], which counts at [CACHED_WEIGHT]. */
    fun weightedTokens(input: Long, cached: Long, output: Long): Long {
        val hit = cached.coerceIn(0, input)
        return (input - hit) + (hit * CACHED_WEIGHT).toLong() + output
    }

    fun plan(
        dailyLimit: Int,
        usedToday: Int,
        /** [weightedTokens] spent today. */
        tokensToday: Long,
        expectedChapters: Double?,
    ): Plan {
        if (dailyLimit <= 0) return Plan.Stop
        if (tokensToday >= dailyLimit.toLong() * TOKENS_PER_COMMENT_CAP) return Plan.Stop
        val remaining = dailyLimit - usedToday
        if (remaining < FALLBACK_COMMENTS) return Plan.Stop
        val reserve = floor(dailyLimit * RESERVE_SHARE).toInt()
        val spendable = remaining - reserve
        val chapters = (expectedChapters ?: DEFAULT_CHAPTERS).coerceAtLeast(1.0)
        val cap = floor(spendable * 0.9 / chapters).toInt()
        return if (cap < FALLBACK_COMMENTS) Plan.Fallback else Plan.Full(cap)
    }

    /**
     * Chapters the reader will probably still read today: minutes left (14-day daily average minus
     * today's reading, at least 10) at [charsPerMinute], over the book's average chapter length.
     */
    fun expectedChapters(
        averageDailyMinutes: Double?,
        minutesToday: Double,
        averageChapterChars: Double?,
        charsPerMinute: Double = DEFAULT_CHARS_PER_MINUTE,
    ): Double? {
        if (averageDailyMinutes == null || averageChapterChars == null || averageChapterChars <= 0) return null
        val minutes = (averageDailyMinutes - minutesToday).coerceAtLeast(10.0)
        return minutes * charsPerMinute / averageChapterChars
    }
}
