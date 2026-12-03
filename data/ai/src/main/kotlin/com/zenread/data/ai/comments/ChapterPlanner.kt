package com.zenread.data.ai.comments

import kotlin.random.Random

/**
 * Turns one chapter window's sentences and call ①'s answer into comment slots (docs/ai-comments.md
 * §5–§6): local heat → merged heat → allocation → fillers → personas. Pure.
 */
object ChapterPlanner {
    data class Plan(
        val heat: DoubleArray,
        val slots: List<CommentSlot>,
        /** sid → names that comments on it must not mention (§8.1). */
        val spoilers: Map<Int, Set<String>>,
    )

    fun plan(
        sentences: List<Sentence>,
        paragraphCount: Int,
        hot: Map<Int, Pair<Int, HotType>>,
        newNames: Set<String>,
        highlightedParagraphs: Set<Int>,
        genre: String?,
        budget: Int,
        cast: List<CastMember>,
        random: Random,
        params: CommentAllocator.Params,
    ): Plan {
        val local = LocalHeat.score(
            sentences,
            paragraphCount,
            LocalHeat.Context(
                newNames = newNames,
                highlightedParagraphs = highlightedParagraphs,
                genreWords = genre?.let { LocalHeat.GENRES[it] }.orEmpty(),
            ),
        )
        val heat = CommentAllocator.mergeHeat(local, hot.mapValues { it.value.first }, params)
        val counts = CommentAllocator.allocate(heat, budget, random, params)
        val fillers = CommentAllocator.fillers(heat, counts, random)
        val demands = sentences.indices.filter { counts[it] > 0 }.map { i ->
            PersonaPicker.Demand(sentences[i], hot[i]?.second ?: HotType.DAILY, counts[i])
        } + fillers.map { PersonaPicker.Demand(sentences[it], HotType.DAILY, 1, filler = true) }
        val slots = PersonaPicker.assign(demands, cast, random)
        return Plan(heat, slots, spoilers(sentences, newNames))
    }

    /** The reserve-mode plan (§9.2): a few comments on the locally hottest sentences, no call ①. */
    fun fallback(
        sentences: List<Sentence>,
        paragraphCount: Int,
        count: Int,
        cast: List<CastMember>,
        random: Random,
    ): Plan {
        val heat = LocalHeat.score(sentences, paragraphCount)
        val top = heat.indices.sortedByDescending { heat[it] }.take(count)
        val demands = top.map { PersonaPicker.Demand(sentences[it], HotType.DAILY, 1) }
        return Plan(heat, PersonaPicker.assign(demands, cast, random), emptyMap())
    }

    /**
     * For each sentence, the names new in this chapter whose first mention comes after it: a
     * comment on an earlier sentence that names them is talking about what comes next.
     */
    fun spoilers(sentences: List<Sentence>, newNames: Set<String>): Map<Int, Set<String>> {
        if (newNames.isEmpty()) return emptyMap()
        val first = newNames.associateWith { name -> sentences.firstOrNull { it.text.contains(name) }?.sid }
        return sentences.associate { s ->
            s.sid to first.filter { (_, sid) -> sid != null && sid > s.sid }.keys
        }.filterValues { it.isNotEmpty() }
    }
}
