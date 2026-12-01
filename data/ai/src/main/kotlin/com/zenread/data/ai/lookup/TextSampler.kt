package com.zenread.data.ai.lookup

/**
 * Fits the text read so far into a prompt budget. Pure. Sections keep their order; when the
 * whole text does not fit, each section gets a share proportional to its length (at least
 * [MIN_SHARE]) and contributes evenly spaced windows, with `…` marking skipped text. The most
 * recent section gets double weight, since the reader remembers it least as background.
 */
object TextSampler {
    const val MIN_SHARE = 200
    const val WINDOW = 600
    const val GAP = "\n…\n"

    fun sample(sections: List<String>, budget: Int): String {
        val texts = sections.map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty() || budget <= 0) return ""
        val total = texts.sumOf { it.length }
        if (total + (texts.size - 1) * GAP.length <= budget) return texts.joinToString(GAP)

        val weights = texts.mapIndexed { i, t -> if (i == texts.lastIndex) t.length * 2L else t.length.toLong() }
        val weightSum = weights.sum().toDouble()
        val usable = (budget - texts.size * GAP.length).coerceAtLeast(texts.size)
        val out = StringBuilder()
        texts.forEachIndexed { i, text ->
            val share = maxOf(MIN_SHARE, (usable * (weights[i] / weightSum)).toInt()).coerceAtMost(text.length)
            if (out.isNotEmpty()) out.append(GAP)
            out.append(windows(text, share))
        }
        return out.toString().takeLast(budget)
    }

    /** [share] characters of [text] as evenly spaced windows, always ending with its tail. */
    internal fun windows(text: String, share: Int): String {
        if (text.length <= share) return text
        val count = maxOf(1, share / WINDOW)
        val size = share / count
        if (count == 1) return text.takeLast(size)
        val stride = (text.length - size).toDouble() / (count - 1)
        return (0 until count).joinToString(GAP) { k ->
            val start = (k * stride).toInt().coerceIn(0, text.length - size)
            text.substring(start, start + size)
        }
    }
}
