package com.zenread.data.ai.comments

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * How many comments a chapter gets and how they spread over its sentences
 * (docs/ai-comments.md §5.2–§5.4). Pure; randomness comes from the caller's seeded [Random].
 */
object CommentAllocator {
    data class Params(
        val a: Double = 1.0,
        val b: Double = 1.5,
        val s0: Double = 0.3,
        val gamma: Double = 1.6,
        /** Expected counts below this are dropped. */
        val threshold: Double = 0.35,
        val perSentenceMax: Int = 8,
    )

    /** Chapter length that gets the base budget unscaled. */
    const val REFERENCE_CHARS = 3_000
    const val MAX_FILLERS = 2

    /** `heat_i = (0.2 + L_i)^a × (s0 + S_i)^b`; [semantic] maps sid → model score 1–5. */
    fun mergeHeat(local: DoubleArray, semantic: Map<Int, Int>, params: Params = Params()): DoubleArray =
        DoubleArray(local.size) { i ->
            val s = (semantic[i] ?: 0).coerceIn(0, 5)
            (0.2 + local[i]).pow(params.a) * (params.s0 + s).pow(params.b)
        }

    /** Mean of the top five heats: the chapter's own heat signal. */
    fun topMean(heat: DoubleArray): Double {
        if (heat.isEmpty()) return 0.0
        val top = heat.sortedArrayDescending().take(5)
        return top.average()
    }

    /**
     * `H_c`: this chapter's [topMean] against the median of earlier chapters of the book
     * (null for the first one), nudged by the model's 1–5 [modelHeat].
     */
    fun chapterHeat(topMean: Double, bookMedian: Double?, modelHeat: Int?): Double {
        val relative = if (bookMedian == null || bookMedian <= 0.0) 1.0 else (topMean / bookMedian).coerceIn(0.5, 2.0)
        val nudge = 0.8 + 0.1 * (modelHeat ?: 2).coerceIn(1, 5)
        return relative * nudge
    }

    /** `P(k)`: early chapters draw more comments, later ones never under half. [chapterNumber] is 1-based. */
    fun popularity(chapterNumber: Int): Double = max(0.5, chapterNumber.coerceAtLeast(1).toDouble().pow(-0.2))

    /** `B_c` before pacing: base × heat × popularity × length, capped by [chapterMax]. */
    fun chapterBudget(base: Int, heat: Double, popularity: Double, chars: Int, chapterMax: Int): Int {
        val length = (chars.toDouble() / REFERENCE_CHARS).coerceIn(0.3, 2.0)
        return (base * heat * popularity * length).roundToInt().coerceIn(0, chapterMax)
    }

    /**
     * Comments per sentence: `λ_i = budget × heat_i^γ / Σheat^γ`, stochastically rounded, dropped
     * under the threshold, capped per sentence. Capped or dropped share is not redistributed.
     */
    fun allocate(heat: DoubleArray, budget: Int, random: Random, params: Params = Params()): IntArray {
        val counts = IntArray(heat.size)
        if (budget <= 0 || heat.isEmpty()) return counts
        val weights = DoubleArray(heat.size) { heat[it].coerceAtLeast(0.0).pow(params.gamma) }
        val total = weights.sum()
        if (total <= 0.0) return counts
        for (i in heat.indices) {
            val lambda = budget * weights[i] / total
            if (lambda < params.threshold) continue
            val whole = floor(lambda)
            val n = whole.toInt() + if (random.nextDouble() < lambda - whole) 1 else 0
            counts[i] = n.coerceAtMost(params.perSentenceMax)
        }
        return counts
    }

    /**
     * One or two throwaway comments ("打卡", "+1") on cool sentences (heat at most the median)
     * that got nothing. Not counted against the budget. Returns sids.
     */
    fun fillers(heat: DoubleArray, counts: IntArray, random: Random): List<Int> {
        if (heat.size < 4) return emptyList()
        val median = heat.sorted()[heat.size / 2]
        val pool = heat.indices.filter { heat[it] <= median && counts[it] == 0 }
        if (pool.isEmpty()) return emptyList()
        val n = random.nextInt(1, MAX_FILLERS + 1).coerceAtMost(pool.size)
        return pool.shuffled(random).take(n).sorted()
    }

    /** Stable seed for (book, chapter, generation version). */
    fun seed(fileHash: String, section: Int, version: Int): Long {
        var h = 1125899906842597L
        for (c in fileHash) h = 31 * h + c.code
        h = 31 * h + section
        h = 31 * h + version
        return h
    }
}
