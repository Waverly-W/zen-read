package com.zenread.data.ai.comments

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/** A comment the model wrote for a slot. */
data class DraftComment(val slot: CommentSlot, val text: String)

/** A comment that survived [CommentPolisher], ready to store. */
data class PolishedComment(val slot: CommentSlot, val text: String, val likes: Int)

/**
 * Post-processing (docs/ai-comments.md §7), in order: banned AI-sounding phrases (dropped, not
 * rewritten), length, near-duplicates on the same sentence, spoiler keywords, emoji, likes. Pure.
 */
object CommentPolisher {
    const val DUPLICATE_JACCARD = 0.5

    private val BANNED_ZH = listOf(
        "细腻地", "细腻的", "不禁", "展现了", "展现出", "让人感受到", "令人感受到", "深刻", "这段描写",
        "作者巧妙", "巧妙地", "令人动容", "跃然纸上", "淋漓尽致", "引人深思", "耐人寻味", "娓娓道来", "扣人心弦",
        "作为一名读者", "作为读者", "总的来说", "不得不说，作者",
    )
    private val BANNED_EN = listOf(
        "beautifully", "masterfully", "a testament to", "delve", "tapestry", "the author skillfully",
        "as a reader", "evokes", "poignant", "in conclusion", "resonates deeply",
    )
    private val EMOJI = listOf("😂", "🤣", "😭", "😅", "🙃", "😤", "👍", "🔥", "💀", "🥲", "😱", "🤔", "👀", "🐶")
    private val STOPS = "。！？!?…，,～~ "

    /**
     * [spoilers] maps sid → words that must not appear in comments on that sentence (§8.1).
     * [english] measures persona lengths in words instead of characters.
     */
    fun polish(
        drafts: List<DraftComment>,
        heat: DoubleArray,
        random: Random,
        spoilers: Map<Int, Set<String>> = emptyMap(),
        english: Boolean = false,
    ): List<PolishedComment> {
        val kept = mutableListOf<PolishedComment>()
        val bySentence = mutableMapOf<Int, MutableList<String>>()
        for (draft in drafts) {
            val persona = draft.slot.persona
            var text = clean(draft.text) ?: continue
            if (isBanned(text)) continue
            text = fitLength(text, persona.maxLength, english) ?: continue
            val sid = draft.slot.sentence.sid
            val siblings = bySentence.getOrPut(sid) { mutableListOf() }
            if (siblings.any { jaccard(it, text) > DUPLICATE_JACCARD }) continue
            if (spoilers[sid].orEmpty().any { it.length >= 2 && text.contains(it, ignoreCase = true) }) continue
            if (persona.emoji > 0 && random.nextDouble() < persona.emoji && EMOJI.none { text.contains(it) }) {
                text += EMOJI[random.nextInt(EMOJI.size)]
            }
            siblings += text
            kept += PolishedComment(draft.slot, text, likes(heat.getOrElse(sid) { 1.0 }, draft.slot.filler, random))
        }
        return kept
    }

    /** Strips wrapping quotes, list markers, "昵称：" prefixes and whitespace; null if empty. */
    internal fun clean(raw: String): String? {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        text = text.removePrefix("-").removePrefix("*").trim()
        if (text.length >= 2 && text.first() in "\"“「" && text.last() in "\"”」") text = text.substring(1, text.length - 1).trim()
        return text.takeIf { it.isNotEmpty() }
    }

    internal fun isBanned(text: String): Boolean =
        BANNED_ZH.any { text.contains(it) } || BANNED_EN.any { text.contains(it, ignoreCase = true) }

    /** Over 1.5× the persona's max: cut at the last stop within it; still too long: dropped. */
    internal fun fitLength(text: String, max: Int, english: Boolean): String? {
        val limit = (max * 1.5).roundToInt().coerceAtLeast(4)
        if (english) {
            val words = text.split(' ')
            return if (words.size <= limit) text else null
        }
        if (text.length <= limit) return text
        val cut = text.substring(0, limit).indexOfLast { it in STOPS }
        if (cut < limit / 2) return null
        return text.substring(0, cut + 1).trimEnd(' ', '，', ',')
    }

    internal fun jaccard(a: String, b: String): Double {
        val x = bigrams(a)
        val y = bigrams(b)
        if (x.isEmpty() || y.isEmpty()) return if (a == b) 1.0 else 0.0
        val common = x.count { it in y }
        return common.toDouble() / (x.size + y.size - common)
    }

    private fun bigrams(text: String): Set<String> {
        val t = text.lowercase().filter { it.isLetterOrDigit() }
        return if (t.length < 2) setOf(t).filter { it.isNotEmpty() }.toSet() else (0 until t.length - 1).map { t.substring(it, it + 2) }.toSet()
    }

    /** Pareto(α≈1.2) likes scaled by the sentence's heat; fillers get few. */
    internal fun likes(heat: Double, filler: Boolean, random: Random): Int {
        val u = random.nextDouble().coerceAtLeast(1e-9)
        val pareto = u.pow(-1.0 / 1.2) - 1.0
        val scale = if (filler) 0.5 else 2.0 + 6.0 * heat.coerceIn(0.0, 3.0)
        return (pareto * scale).roundToInt().coerceIn(0, 9_999)
    }
}
