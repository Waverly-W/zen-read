package com.zenread.data.ai.comments

/**
 * Zero-token heat prior for every sentence (docs/ai-comments.md §5.1). Pure. Each feature adds
 * its weight; the sum is clamped to `[0, 1]`.
 */
object LocalHeat {
    data class Weights(
        val standaloneShort: Double = 0.25,
        val chapterEnd: Double = 0.20,
        val chapterStart: Double = 0.08,
        val punctuationMax: Double = 0.15,
        val surprise: Double = 0.12,
        val dialogue: Double = 0.08,
        val debut: Double = 0.12,
        val quotable: Double = 0.10,
        val genre: Double = 0.08,
        val highlighted: Double = 0.30,
    )

    /** Per-chapter inputs besides the sentences themselves. */
    data class Context(
        /** Names first seen in this chapter (from the story card; empty if unknown). */
        val newNames: Set<String> = emptySet(),
        /** Paragraph indexes the reader highlighted or annotated. */
        val highlightedParagraphs: Set<Int> = emptySet(),
        val genreWords: List<String> = emptyList(),
    )

    const val STANDALONE_MAX = 30
    private const val END_PARAGRAPHS = 3
    private const val START_PARAGRAPHS = 2

    private val SURPRISE = listOf(
        "竟然", "没想到", "原来", "居然", "难道", "然而", "不料", "谁知", "怎么可能", "果然", "终于", "原来如此",
        "suddenly", "but then", "turns out", "impossible", "finally",
    )
    private val QUOTABLE = listOf(
        Regex("不是.{1,20}而是"),
        Regex("所谓.{1,20}"),
        Regex("^.{2,12}[，,].{2,12}$"),
        Regex("(人生|世间|命运|这世上|有些人|真正的)"),
    )
    private val MARKS = Regex("[！!？?…—]")

    fun score(
        sentences: List<Sentence>,
        paragraphCount: Int,
        context: Context = Context(),
        weights: Weights = Weights(),
    ): DoubleArray = DoubleArray(sentences.size) { i ->
        val s = sentences[i]
        val text = s.text
        var heat = 0.0
        if (s.standalone && text.length <= STANDALONE_MAX) heat += weights.standaloneShort
        if (s.paragraph >= paragraphCount - END_PARAGRAPHS) heat += weights.chapterEnd
        if (s.paragraph < START_PARAGRAPHS) heat += weights.chapterStart
        val marks = MARKS.findAll(text).count()
        if (marks > 0) heat += (weights.punctuationMax * marks * 10.0 / text.length.coerceAtLeast(10)).coerceAtMost(weights.punctuationMax)
        if (SURPRISE.any { text.contains(it, ignoreCase = true) }) heat += weights.surprise
        if (isDialogue(text)) heat += weights.dialogue
        if (context.newNames.any { it.isNotBlank() && text.contains(it) }) heat += weights.debut
        if (text.length in 15..40 && QUOTABLE.any { it.containsMatchIn(text) }) heat += weights.quotable
        if (context.genreWords.any { text.contains(it) }) heat += weights.genre
        if (s.paragraph in context.highlightedParagraphs) heat += weights.highlighted
        heat.coerceIn(0.0, 1.0)
    }

    private fun isDialogue(text: String): Boolean =
        text.any { it == '“' || it == '「' } || (text.count { it == '"' } >= 2)

    /** Genre vocabularies (§5.1); picked by the story card's genre guess. */
    val GENRES: Map<String, List<String>> = mapOf(
        "xuanhuan" to listOf("突破", "境界", "丹田", "灵气", "功法", "宗门", "渡劫", "神识", "法宝", "秘境"),
        "romance" to listOf("心跳", "脸红", "吻", "拥抱", "喜欢你", "表白", "牵手"),
        "suspense" to listOf("尸体", "凶手", "线索", "失踪", "血迹", "监控", "密室"),
        "urban" to listOf("公司", "合同", "老板", "亿", "豪车", "打脸"),
    )
}
