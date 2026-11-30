package com.zenread.feature.quotecard

/**
 * Text rules for quote cards, kept free of Android and Compose so they can be unit-tested.
 *
 * Lengths are measured in *weight*: a CJK (wide) character counts 2, anything else 1, which
 * roughly matches how much line space each takes. The same limits then work for Chinese and
 * English text.
 */
internal object QuoteCardText {
    /** About 350 CJK characters or 700 Latin characters (~120 words). */
    const val MAX_QUOTE_WEIGHT = 700

    /** About 150 CJK characters or 300 Latin characters. */
    const val MAX_NOTE_WEIGHT = 300

    const val ELLIPSIS = "…"

    /** A word is not split when a space lies within this many characters before the cut. */
    private const val WORD_BACKTRACK = 24

    /** Font size steps for the quote, largest first. */
    enum class QuoteSize(val fontSp: Float, val lineHeightSp: Float, val maxWeight: Int) {
        LARGE(24f, 40f, 80),
        MEDIUM(20f, 34f, 200),
        SMALL(18f, 31f, 420),
        SMALLEST(16f, 28f, Int.MAX_VALUE),
    }

    fun isWide(codePoint: Int): Boolean =
        codePoint in 0x1100..0x115F || // Hangul Jamo
            codePoint in 0x2E80..0xA4CF || // CJK radicals, kana, CJK ideographs, Yi
            codePoint in 0xAC00..0xD7A3 || // Hangul syllables
            codePoint in 0xF900..0xFAFF || // CJK compatibility ideographs
            codePoint in 0xFE30..0xFE4F || // CJK compatibility forms
            codePoint in 0xFF00..0xFF60 || // full-width forms
            codePoint in 0xFFE0..0xFFE6 ||
            codePoint in 0x20000..0x3FFFD // CJK extensions B and later

    fun weight(text: String): Int {
        var total = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            total += if (isWide(cp)) 2 else 1
            i += Character.charCount(cp)
        }
        return total
    }

    fun containsWide(text: String): Boolean = text.codePoints().anyMatch(::isWide)

    /**
     * Trims every line, collapses runs of spaces and drops blank lines, keeping one line break
     * between paragraphs.
     */
    fun normalize(text: String): String =
        text.lineSequence()
            .map { it.trim().replace(SPACES, " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    /** [text] cut to at most [maxWeight] (ellipsis included), ending with [ELLIPSIS] when cut. */
    fun truncate(text: String, maxWeight: Int): String {
        if (weight(text) <= maxWeight) return text
        val budget = maxWeight - weight(ELLIPSIS)
        var used = 0
        var cut = 0
        while (cut < text.length) {
            val cp = text.codePointAt(cut)
            val w = if (isWide(cp)) 2 else 1
            if (used + w > budget) break
            used += w
            cut += Character.charCount(cp)
        }
        // Latin text: end at a word boundary instead of inside a word.
        if (cut < text.length && !text[cut].isWhitespace() && !isWide(text.codePointAt(cut))) {
            val space = text.lastIndexOf(' ', cut - 1)
            if (space > 0 && cut - space <= WORD_BACKTRACK) cut = space
        }
        return text.substring(0, cut).trimEnd { it.isWhitespace() || it in TRAILING_PUNCTUATION } + ELLIPSIS
    }

    fun prepareQuote(text: String): String = truncate(normalize(text), MAX_QUOTE_WEIGHT)

    fun prepareNote(text: String): String = truncate(normalize(text), MAX_NOTE_WEIGHT)

    /** Longer quotes step down to smaller type so the card stays a readable shape. */
    fun quoteSize(quote: String): QuoteSize {
        val w = weight(quote)
        return QuoteSize.entries.first { w <= it.maxWeight }
    }

    /** Chinese and Japanese titles go in 《》, as is customary; others stay as they are. */
    fun displayTitle(title: String): String {
        val t = title.trim()
        if (t.isEmpty() || !containsWide(t) || t.startsWith("《")) return t
        return "《$t》"
    }

    private val SPACES = Regex("[ \\t\\u00A0]+")
    private const val TRAILING_PUNCTUATION = ",，、;；:：—-"
}
