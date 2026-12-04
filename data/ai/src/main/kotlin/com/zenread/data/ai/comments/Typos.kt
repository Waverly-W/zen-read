package com.zenread.data.ai.comments

import kotlin.random.Random

/**
 * The slips people make typing on a phone (a persona's `typo` rate, docs/ai-comments.md §7):
 * one homophone swap per comment. Pure.
 */
object Typos {
    private val ZH = listOf(
        "已经" to "以经",
        "在" to "再",
        "再" to "在",
        "的" to "得",
        "得" to "的",
        "地" to "的",
        "那" to "哪",
        "哪" to "那",
        "做" to "作",
        "像" to "象",
        "吗" to "嘛",
        "账" to "帐",
        "竟然" to "竞然",
        "厉害" to "利害",
    )
    private val EN = listOf(
        "you're" to "your",
        "it's" to "its",
        "than" to "then",
        "their" to "there",
        "definitely" to "definately",
        "don't" to "dont",
        "I'm" to "im",
        "probably" to "prolly",
    )

    /** [text] with one slip, or unchanged when none fits. */
    fun apply(text: String, english: Boolean, random: Random): String {
        val fits = (if (english) EN else ZH).mapNotNull { (from, to) ->
            val at = occurrences(text, from, english)
            if (at.isEmpty()) null else Triple(from, to, at)
        }
        if (fits.isEmpty()) return text
        val (from, to, at) = fits[random.nextInt(fits.size)]
        val i = at[random.nextInt(at.size)]
        return text.substring(0, i) + to + text.substring(i + from.length)
    }

    private fun occurrences(text: String, word: String, english: Boolean): List<Int> {
        val out = mutableListOf<Int>()
        var i = text.indexOf(word, ignoreCase = english)
        while (i >= 0) {
            val end = i + word.length
            val whole = !english ||
                ((i == 0 || !text[i - 1].isLetter()) && (end == text.length || !text[end].isLetter()))
            if (whole) out += i
            i = text.indexOf(word, i + 1, ignoreCase = english)
        }
        return out
    }
}
