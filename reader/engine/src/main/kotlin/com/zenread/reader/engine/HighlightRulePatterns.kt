package com.zenread.reader.engine

/**
 * The patterns of the in-text highlight rules (docs/highlight-rules.md). They run in the page as
 * JavaScript regular expressions with the flags `gu`, over the text of one block element at a
 * time, so `^` and `$` are the start and end of a paragraph. `highlight-rules.json` in the test
 * resources checks them in both Kotlin and node.
 */
object HighlightRulePatterns {
    /** Longest pattern `custom-highlight.js` accepts. */
    const val MAX_LENGTH = 512

    /**
     * Text in quotes, the marks included. A speech that runs over several paragraphs has no closing
     * quote in the first ones, so an open curly or corner quote reaches to the end of the paragraph.
     * Straight quotes pair up in order; after a letter or digit (5", '90s") they do not open.
     */
    const val DIALOGUE =
        """“[^“”]+(?:”|$)|「[^「」]+(?:」|$)|『[^『』]+(?:』|$)|(?<![A-Za-z0-9])"[^"]+"|＂[^＂]+＂"""

    /** A paragraph that starts with 作者有话说, 作者的话 or PS and a colon, or is only that title. */
    const val AUTHOR_NOTES =
        """^[\s　]*[（(【［\[〔]?\s*(?:(?:作者有[话話]要?[说說]|作者的[话話]|作者按|作者注)\s*(?:[:：】］\]〕）)]|$)|""" +
            """[Pp]\s?[.．]?\s?[Ss]\s?[.．]?\s*[:：])[\s\S]*"""

    /** Letters that must not touch a Latin, Cyrillic or Greek word, so "Ann" does not match "Anna". */
    private const val LETTER = """[\p{sc=Latn}\p{sc=Cyrl}\p{sc=Grek}\p{M}\p{N}]"""
    private const val BOUNDED_START = "(?<!$LETTER)(?:"
    private const val BOUNDED_END = ")(?!$LETTER)"

    /** One pattern for all of [words]; it may be longer than [MAX_LENGTH]. */
    fun words(words: List<String>): String {
        val (bounded, plain) = longestFirst(words).partition(::isBounded)
        return listOfNotNull(
            bounded.takeIf { it.isNotEmpty() }?.joinToString("|", BOUNDED_START, BOUNDED_END, transform = ::escape),
            plain.takeIf { it.isNotEmpty() }?.joinToString("|", transform = ::escape),
        ).joinToString("|")
    }

    /** [words] spread over at most [limit] patterns of up to [MAX_LENGTH]; what does not fit is left out. */
    fun chunks(words: List<String>, limit: Int): List<String> {
        val (bounded, plain) = longestFirst(words).partition(::isBounded)
        val patterns = plain.pack(MAX_LENGTH) +
            bounded.pack(MAX_LENGTH - BOUNDED_START.length - BOUNDED_END.length).map { BOUNDED_START + it + BOUNDED_END }
        return patterns.take(limit)
    }

    private fun List<String>.pack(room: Int): List<String> {
        val packed = mutableListOf<StringBuilder>()
        for (word in map(::escape)) {
            if (word.length > room) continue
            val last = packed.lastOrNull()
            if (last != null && last.length + 1 + word.length <= room) last.append('|').append(word)
            else packed += StringBuilder(word)
        }
        return packed.map { it.toString() }
    }

    private fun longestFirst(words: List<String>) = words.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }

    private fun isBounded(word: String): Boolean =
        isBoundedLetter(word.codePointAt(0)) || isBoundedLetter(word.codePointBefore(word.length))

    private fun isBoundedLetter(codePoint: Int): Boolean =
        Character.isDigit(codePoint) || Character.isLetter(codePoint) && when (Character.UnicodeScript.of(codePoint)) {
            Character.UnicodeScript.LATIN, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK -> true
            else -> false
        }

    /**
     * [word] as a literal. The `u` flag allows escaping only syntax characters. Books write the
     * apostrophe and the dot in translated names in several ways and may break a line at a space.
     */
    private fun escape(word: String): String = buildString {
        var space = false
        for (c in word.trim()) {
            if (c.isWhitespace()) {
                if (!space) append("""\s+""")
                space = true
                continue
            }
            space = false
            when (c) {
                in SYNTAX -> append('\\').append(c)
                '\'', '’' -> append("['’]")
                in NAME_DOTS -> append("[$NAME_DOTS]")
                else -> append(c)
            }
        }
    }

    private const val SYNTAX = """^$\.*+?()[]{}|/"""

    /** The dots between the parts of a translated name: 伊丽莎白·班内特. */
    const val NAME_DOTS = "·•・‧"
}
