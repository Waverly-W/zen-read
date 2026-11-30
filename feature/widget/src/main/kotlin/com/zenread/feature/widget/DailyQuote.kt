package com.zenread.feature.widget

/** A highlight or note that the daily-quote widget may show. */
data class QuoteCandidate(
    /** Local annotation id; stable for the life of the annotation on this device. */
    val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val cfi: String,
    val text: String,
    val note: String?,
)

/**
 * Picks the daily quote. Pure, so the choice is testable and the same on every call during a day.
 *
 * Each candidate gets a score from a hash of (day, annotation id); candidates are ranked by score
 * and the quote of the day is the first one. The refresh button moves down the ranking by [shift]
 * steps, so every press shows a different quote and all of them come round before any repeats.
 * Ranking by per-candidate scores (rather than `index = hash(day) % size`) keeps the choice stable
 * while highlights are added or deleted: it only changes if the new one ranks higher, or the
 * chosen one is deleted.
 */
object DailyQuotePicker {
    fun pick(candidates: List<QuoteCandidate>, day: Long, shift: Int = 0): QuoteCandidate? {
        val usable = candidates.filter { isUsable(it) }
        if (usable.isEmpty()) return null
        val ranked = usable.sortedWith(
            compareByDescending<QuoteCandidate> { score(day, it.annotationId) }.thenBy { it.annotationId },
        )
        return ranked[Math.floorMod(shift, ranked.size)]
    }

    /** Highlights with text or a note; empty marks have nothing to show. */
    fun isUsable(candidate: QuoteCandidate): Boolean =
        candidate.text.isNotBlank() || !candidate.note.isNullOrBlank()

    /** SplitMix64 of the pair: fast, well mixed and identical on every device and run. */
    internal fun score(day: Long, id: Long): Long {
        var z = day * -0x61c8864680b583ebL + id
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
}

/** Text helpers for the widgets; pure Kotlin. */
object WidgetText {
    /** Whitespace runs (including line breaks) become one space, so a quote reads as one paragraph. */
    fun oneLine(text: String): String = text.trim().replace(WHITESPACE, " ")

    /** Chinese and Japanese titles go in 《》, as is customary; others stay as they are. */
    fun displayTitle(title: String): String {
        val t = title.trim()
        if (t.isEmpty() || t.startsWith("《") || t.none(::isWide)) return t
        return "《$t》"
    }

    /** The quote's body: the highlighted text, or the note when the mark has no text. */
    fun quoteBody(candidate: QuoteCandidate): String =
        oneLine(candidate.text.ifBlank { candidate.note.orEmpty() })

    /** The reader's note shown under the quote, when it has both. */
    fun quoteNote(candidate: QuoteCandidate): String? =
        candidate.note?.takeIf { it.isNotBlank() && candidate.text.isNotBlank() }?.let(::oneLine)

    private fun isWide(c: Char): Boolean =
        Character.UnicodeScript.of(c.code).let {
            it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA ||
                it == Character.UnicodeScript.KATAKANA
        }

    private val WHITESPACE = Regex("\\s+")
}
