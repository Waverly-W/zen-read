package com.zenread.data.ai.comments

import java.text.BreakIterator
import java.util.Locale

/**
 * Splits a chapter's paragraphs into sentences (docs/ai-comments.md §3.1). Pure; offsets are
 * into each paragraph's text as given.
 *
 * Chinese rules: break after `。！？!?` and after an ellipsis (`……` / `…` / `...`), with closing
 * quotes and brackets kept on the sentence they close. No break inside quotes unless the quoted
 * part alone runs past [QUOTE_LIMIT]. Sentences over [MAX_LENGTH] are cut at commas. Fragments
 * under [MIN_LENGTH] are merged into a neighbour, except a paragraph that is one short line.
 */
object SentenceSplitter {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 150
    const val QUOTE_LIMIT = 60

    private const val TERMINALS = "。！？!?"
    private const val CLOSERS = "”’」』）)】》\"'"
    private const val OPENERS = "“‘「『"
    private const val COMMAS = "，,、；;："

    fun split(paragraphs: List<Paragraph>, locale: Locale = Locale.CHINESE): List<Sentence> {
        val out = mutableListOf<Sentence>()
        paragraphs.forEachIndexed { index, paragraph ->
            val text = paragraph.text
            if (text.isBlank()) return@forEachIndexed
            val spans = if (isCjk(text)) cjkSpans(text) else latinSpans(text, locale)
            val trimmed = spans.mapNotNull { trim(text, it) }
            val standalone = trimmed.size == 1
            for ((start, end) in trimmed) {
                out += Sentence(out.size, index, start, end, text.substring(start, end), standalone)
            }
        }
        return out
    }

    internal fun isCjk(text: String): Boolean {
        var cjk = 0
        var letters = 0
        for (c in text) {
            if (Character.UnicodeScript.of(c.code).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA || it == Character.UnicodeScript.HANGUL }) cjk++
            else if (c.isLetter()) letters++
        }
        return cjk > 0 && cjk * 2 >= letters
    }

    internal fun cjkSpans(text: String): List<IntRange> {
        val raw = mutableListOf<IntRange>()
        var start = 0
        var depth = 0
        var quoteStart = -1
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c in OPENERS -> {
                    if (depth == 0) quoteStart = i
                    depth++
                }
                c in "”’」』" -> if (depth > 0) {
                    depth--
                    // “你来了。”“嗯。” — a finished quoted sentence followed by another quote.
                    val finished = i > 0 && (text[i - 1] in TERMINALS || text[i - 1] == '…')
                    if (depth == 0 && finished && i + 1 < text.length && text[i + 1] in OPENERS) {
                        raw += start..i
                        start = i + 1
                    }
                }
            }
            val ellipsis = c == '…' || (c == '.' && text.startsWith("...", i))
            val terminal = c in TERMINALS || ellipsis
            if (terminal) {
                var j = i + 1
                // Runs like "！！！", "？！", "……", "..." end together.
                while (j < text.length && (text[j] in TERMINALS || text[j] == '…' || text[j] == '.')) j++
                val insideLongQuote = depth > 0 && i - quoteStart > QUOTE_LIMIT
                if (depth == 0 || insideLongQuote) {
                    while (j < text.length && text[j] in CLOSERS) {
                        if (text[j] in "”’」』" && depth > 0) depth--
                        j++
                    }
                    // A quote closed by `”` followed by narration (“走！”他说。) stays one sentence.
                    if (depth == 0 || insideLongQuote) {
                        raw += start until j
                        start = j
                    }
                }
                i = j
                continue
            }
            i++
        }
        if (start < text.length) raw += start until text.length
        return mergeShort(cutLong(text, raw), text)
    }

    private fun latinSpans(text: String, locale: Locale): List<IntRange> {
        val iterator = BreakIterator.getSentenceInstance(locale)
        iterator.setText(text)
        val raw = mutableListOf<IntRange>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            raw += start until end
            start = end
            end = iterator.next()
        }
        return mergeShort(cutLong(text, raw), text)
    }

    private fun cutLong(text: String, spans: List<IntRange>): List<IntRange> = spans.flatMap { span ->
        if (span.last - span.first + 1 <= MAX_LENGTH) return@flatMap listOf(span)
        val parts = mutableListOf<IntRange>()
        var from = span.first
        while (span.last + 1 - from > MAX_LENGTH) {
            // Last comma within the limit, else a hard cut.
            val window = text.substring(from, from + MAX_LENGTH)
            val cut = window.indexOfLast { it in COMMAS }.takeIf { it >= MAX_LENGTH / 3 }?.let { from + it + 1 }
                ?: (from + MAX_LENGTH)
            parts += from until cut
            from = cut
        }
        parts += from..span.last
        parts
    }

    private fun mergeShort(spans: List<IntRange>, text: String): List<IntRange> {
        if (spans.size <= 1) return spans
        val out = ArrayDeque<IntRange>()
        for (span in spans) {
            val length = text.substring(span.first, span.last + 1).trim().length
            val last = out.lastOrNull()
            if (length < MIN_LENGTH && last != null) {
                out[out.size - 1] = last.first..span.last
            } else if (last != null && text.substring(last.first, last.last + 1).trim().length < MIN_LENGTH) {
                out[out.size - 1] = last.first..span.last
            } else {
                out += span
            }
        }
        return out
    }

    /** Drops surrounding whitespace; null when nothing is left. */
    private fun trim(text: String, span: IntRange): Pair<Int, Int>? {
        var start = span.first
        var end = span.last + 1
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        return if (end > start) start to end else null
    }
}
