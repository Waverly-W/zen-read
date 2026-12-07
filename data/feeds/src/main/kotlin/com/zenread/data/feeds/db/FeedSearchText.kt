// Tokeniser copied from this project's data:ai `rag/TextChunker.kt` (TextTokenizer, GPL-3.0-or-later),
// itself ported from Modu / ReadAny. Kept as a copy because data:feeds must not depend on data:ai.
// Changes: queries AND their terms (a search box, not retrieval ranking); adds HTML → text.
package com.zenread.data.feeds.db

import org.jsoup.Jsoup

/**
 * Full-text search terms for `feed_items_fts` (docs/feeds.md §7): words, plus CJK unigrams and
 * bigrams, so Chinese is searchable without a word segmenter (ARCHITECTURE §6).
 */
object FeedSearchText {
    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")

    /** Indexed text per item is capped; feeds rarely carry more and FTS rows stay small. */
    const val MAX_INDEXED_CHARS = 20_000

    private fun isCjk(c: Char): Boolean = c.code >= 0x2E80 && Character.isLetter(c)

    /** Plain text of an HTML fragment (block boundaries become spaces). */
    fun plainText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        if ('<' !in html && '&' !in html) return html.trim()
        return Jsoup.parseBodyFragment(html).text().trim()
    }

    /** Terms stored in FTS5: words, CJK unigrams and CJK bigrams. */
    fun indexTerms(input: String): String = buildString {
        scriptRuns(input.take(MAX_INDEXED_CHARS)).forEach { (run, cjk) ->
            if (cjk) {
                run.forEach { append(it).append(' ') }
                run.windowed(2).forEach { append(it).append(' ') }
            } else {
                append(run).append(' ')
            }
        }
    }.trimEnd()

    /** Query terms: words and CJK bigrams (a unigram for a lone character). */
    fun queryTerms(input: String, limit: Int = 32): List<String> = scriptRuns(input).flatMap { (run, cjk) ->
        when {
            !cjk -> listOf(run)
            run.length == 1 -> listOf(run)
            else -> run.windowed(2)
        }
    }.distinct().take(limit)

    /** FTS5 MATCH expression requiring every term, or null when there is nothing to match. */
    fun ftsQuery(input: String): String? {
        val terms = queryTerms(input)
        if (terms.isEmpty()) return null
        return terms.joinToString(" AND ") { "\"" + it.replace("\"", "\"\"") + "\"" }
    }

    private fun scriptRuns(input: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        input.lowercase().split(SPLIT).forEach { word ->
            if (word.isEmpty()) return@forEach
            var start = 0
            for (i in 1..word.length) {
                if (i == word.length || isCjk(word[i]) != isCjk(word[start])) {
                    out += word.substring(start, i) to isCjk(word[start])
                    start = i
                }
            }
        }
        return out
    }
}
