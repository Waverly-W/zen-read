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

    /** Emoji that fit the sentence's mood; other types draw from [EMOJI]. */
    private val EMOJI_BY_TYPE: Map<HotType, List<String>> = mapOf(
        HotType.FUNNY to listOf("😂", "🤣", "🐶", "🙃", "💀"),
        HotType.TEARS to listOf("😭", "🥲", "😢"),
        HotType.ANGST to listOf("😭", "🥲", "💔"),
        HotType.HYPE to listOf("🔥", "😤", "👍", "🤩"),
        HotType.CREEPY to listOf("😱", "👀", "🥶"),
        HotType.TWIST to listOf("😱", "👀", "🤯", "😮"),
        HotType.FORESHADOW to listOf("🤔", "👀"),
        HotType.SHIP to listOf("🥰", "🤭", "😍"),
        HotType.GRIPE to listOf("🙃", "😅", "😤"),
    )
    private val STOPS = "。！？!?…，,～~ "

    /** Two comments of one persona opening the same way, within its last [OPENER_WINDOW]: a template. */
    const val OPENER_WINDOW = 4

    /**
     * [spoilers] maps sid → words that must not appear in comments on that sentence (§8.1).
     * [english] measures persona lengths in words instead of characters. [recent] maps persona id
     * → what it said lately in this book, newest first: a comment that repeats one of them, or
     * opens like two of the last few, is dropped.
     */
    fun polish(
        drafts: List<DraftComment>,
        heat: DoubleArray,
        random: Random,
        spoilers: Map<Int, Set<String>> = emptyMap(),
        english: Boolean = false,
        recent: Map<Int, List<String>> = emptyMap(),
    ): List<PolishedComment> {
        val kept = mutableListOf<PolishedComment>()
        val bySentence = mutableMapOf<Int, MutableList<String>>()
        // Newest first, like [recent].
        val history = recent.mapValuesTo(mutableMapOf()) { it.value.toMutableList() }
        for (draft in drafts) {
            val slot = draft.slot
            val persona = slot.persona
            var text = clean(draft.text) ?: continue
            if (!slot.style.catchphrase) text = dropCatchphrase(text, persona.catchphrases) ?: continue
            if (isBanned(text)) continue
            text = fitLength(text, persona.maxLength, english) ?: continue
            val sid = slot.sentence.sid
            val siblings = bySentence.getOrPut(sid) { mutableListOf() }
            if (siblings.any { jaccard(it, text) > DUPLICATE_JACCARD }) continue
            if (spoilers[sid].orEmpty().any { it.length >= 2 && text.contains(it, ignoreCase = true) }) continue
            val said = history.getOrPut(persona.id) { mutableListOf() }
            if (said.any { jaccard(it, text) > DUPLICATE_JACCARD }) continue
            val opening = opener(text, english)
            if (opening != null && said.take(OPENER_WINDOW).count { opener(it, english) == opening } >= 2) continue
            text = casual(text, english, random)
            if (persona.typo > 0 && random.nextDouble() < persona.typo) text = Typos.apply(text, english, random)
            if (persona.emoji > 0 && random.nextDouble() < persona.emoji && EMOJI.none { text.contains(it) }) {
                val pool = EMOJI_BY_TYPE[slot.type] ?: EMOJI
                val emoji = pool[random.nextInt(pool.size)]
                text += if (random.nextDouble() < 0.15) emoji.repeat(3) else emoji
            }
            siblings += text
            said.add(0, text)
            kept += PolishedComment(slot, text, likes(heat.getOrElse(sid) { 1.0 }, slot.filler, random))
        }
        return kept
    }

    /**
     * Cuts a catchphrase the slot did not ask for from the start of the comment ("不一定吧，我觉得…"
     * → "我觉得…"); a comment that is only the catchphrase is dropped (null). One used mid-sentence stays.
     */
    internal fun dropCatchphrase(text: String, catchphrases: List<String>): String? {
        for (phrase in catchphrases.filter { it.isNotBlank() }.sortedByDescending { it.length }) {
            if (!text.startsWith(phrase, ignoreCase = true)) continue
            val rest = text.substring(phrase.length)
            val body = rest.trimStart(*SEPARATORS)
            if (body.isEmpty()) return null
            // "老粉看了都想问" keeps going without a break: the phrase is part of the sentence.
            if (body.length == rest.length) return text
            return body
        }
        return text
    }

    private val SEPARATORS = "，,。.！!？?…~～、：: ".toCharArray()

    /** The first two characters (Chinese) or words (English), past quotes and punctuation. */
    internal fun opener(text: String, english: Boolean): String? {
        if (english) {
            val words = text.lowercase().split(' ').map { w -> w.filter { it.isLetterOrDigit() || it == '\'' } }.filter { it.isNotEmpty() }
            return words.take(2).joinToString(" ").takeIf { words.size >= 2 }
        }
        val t = text.dropWhile { !it.isLetterOrDigit() }
        return t.take(2).takeIf { it.length == 2 }
    }

    /** Phone comments seldom end with a full stop. */
    internal fun casual(text: String, english: Boolean, random: Random): String {
        val stop = if (english) '.' else '。'
        if (text.length < 2 || text.last() != stop || text[text.length - 2] == stop) return text
        return if (random.nextDouble() < (if (english) 0.6 else 0.85)) text.dropLast(1) else text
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
