package com.zenread.feature.reader.autoread

import com.zenread.reader.engine.PageContent
import com.zenread.reader.engine.ReaderEvent

/** Tells one page from another; a new layout of the same place is a new page too. */
data class PageKey(val section: Int, val page: Int, val cfi: String) {
    constructor(location: ReaderEvent.Relocated) : this(location.section, location.chapterPage, location.cfi)
}

/** How long a page takes at speed 1, at the pace foliate-js scrolls with (`reader-auto-scroll.js`). */
object PagePace {
    const val CJK_MS = 200L
    const val WORD_MS = 300L
    const val IMAGE_MS = 5_000L

    /** A page with a line or nothing on it still shows for a moment. */
    const val MIN_MS = 4_000L

    /** When the page could not be read. */
    const val UNKNOWN_MS = 30_000L

    fun millis(content: PageContent?): Long {
        if (content == null) return UNKNOWN_MS
        val (cjk, words) = count(content.text)
        return (cjk * CJK_MS + words * WORD_MS + content.images * IMAGE_MS).coerceAtLeast(MIN_MS)
    }

    /** CJK characters and words of other scripts; "don't" and "well-known" are one word. */
    internal fun count(text: String): Pair<Int, Int> {
        var cjk = 0
        var words = 0
        var inWord = false
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            when {
                isCjk(c) -> {
                    cjk++
                    inWord = false
                }
                Character.isLetterOrDigit(c) -> {
                    if (!inWord) words++
                    inWord = true
                }
                // Joins or accents a word it is in, and never starts one.
                c == '\''.code || c == '’'.code || c == '-'.code || Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                else -> inWord = false
            }
        }
        return cjk to words
    }

    private fun isCjk(c: Int): Boolean = when (Character.UnicodeScript.of(c)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> Character.isLetter(c)
        else -> false
    }
}

/**
 * The time left on one page. It takes [workMs] at speed 1; time passes [speed][advance] times as
 * fast, so changing the speed or pausing keeps the part already read.
 */
class PageDwell(val key: PageKey, private val workMs: Long) {
    private var doneMs = 0.0

    val over: Boolean get() = doneMs >= workMs

    fun advance(elapsedMs: Long, speed: Float) {
        // A stalled main thread is not reading time.
        doneMs += elapsedMs.coerceIn(0, MAX_STEP_MS) * speed.toDouble()
    }

    /** Going on after a pause: leaves time to find the line again. */
    fun resume(speed: Float) {
        doneMs = minOf(doneMs, (workMs - RESUME_MS * speed.toDouble()).coerceAtLeast(0.0))
    }

    companion object {
        const val MAX_STEP_MS = 1_000L
        const val RESUME_MS = 2_000L
    }
}
