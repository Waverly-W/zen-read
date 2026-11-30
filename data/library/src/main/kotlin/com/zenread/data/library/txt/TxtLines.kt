package com.zenread.data.library.txt

import java.io.Reader

/**
 * Reads lines ending in `\n`, `\r\n` or `\r`, so line endings are normalised.
 *
 * A line longer than [maxPiece] chars (some TXT files keep a whole chapter, or
 * the whole book, on one line) is cut into pieces, preferably after a sentence
 * end, so memory stays bounded and no paragraph gets huge. Pieces after the
 * first are flagged [continued] and are never treated as headings.
 */
internal class TxtLineReader(private val reader: Reader, private val maxPiece: Int = MAX_PIECE) {
    private val buffer = CharArray(8192)
    private var position = 0
    private var limit = 0
    private var skipLineFeed = false
    private var eof = false
    private val line = StringBuilder()

    /** Whether the line last returned by [next] continues a cut line. */
    var continued = false
        private set
    private var nextContinued = false

    fun next(): String? {
        while (true) {
            if (position == limit) {
                if (eof) return finishAtEof()
                limit = reader.read(buffer, 0, buffer.size)
                position = 0
                if (limit <= 0) {
                    limit = 0
                    eof = true
                    continue
                }
            }
            val c = buffer[position++]
            if (skipLineFeed) {
                skipLineFeed = false
                if (c == '\n') continue
            }
            when (c) {
                '\n' -> return emit(cut = false)
                '\r' -> {
                    skipLineFeed = true
                    return emit(cut = false)
                }
                else -> {
                    line.append(c)
                    if (line.length >= maxPiece) return emitPiece()
                }
            }
        }
    }

    private fun finishAtEof(): String? = if (line.isEmpty()) null else emit(cut = false)

    private fun emit(cut: Boolean): String {
        val text = line.toString()
        line.setLength(0)
        continued = nextContinued
        nextContinued = cut
        return text
    }

    private fun emitPiece(): String {
        val at = cutPoint()
        val text = line.substring(0, at)
        line.delete(0, at)
        continued = nextContinued
        nextContinued = true
        return text
    }

    /** After the last sentence end or space in the second half; else a hard cut. */
    private fun cutPoint(): Int {
        val end = line.length
        for (i in end - 1 downTo end / 2) {
            if (line[i] in SENTENCE_ENDS) return i + 1
        }
        for (i in end - 1 downTo end / 2) {
            if (line[i].isWhitespace()) return i + 1
        }
        // Never separate a surrogate pair.
        return if (Character.isHighSurrogate(line[end - 1])) end - 1 else end
    }

    companion object {
        const val MAX_PIECE = 4096
        private const val SENTENCE_ENDS = "。！？!?…；;”」』\""
    }
}

internal object TxtText {
    /**
     * Drops characters XML 1.0 cannot carry (C0 controls other than tab, unpaired
     * surrogates, U+FFFE/U+FFFF) plus C1 controls and stray BOMs, then trims
     * ASCII, full-width and no-break spaces at both ends. The leading indentation
     * goes because the reader applies its own first-line indent.
     */
    fun clean(raw: String): String {
        var start = 0
        var end = raw.length
        while (start < end && isTrimmable(raw[start])) start++
        while (end > start && isTrimmable(raw[end - 1])) end--
        if (start == end) return ""
        var dirty = false
        for (i in start until end) {
            if (!isKept(raw, i)) {
                dirty = true
                break
            }
        }
        if (!dirty) return raw.substring(start, end)
        val out = StringBuilder(end - start)
        for (i in start until end) if (isKept(raw, i)) out.append(raw[i])
        // Removing characters can expose more whitespace at the ends.
        return if (out.isNotEmpty() && (isTrimmable(out[0]) || isTrimmable(out[out.length - 1]))) {
            clean(out.toString())
        } else {
            out.toString()
        }
    }

    /** Collapses whitespace runs to one space, for titles. */
    fun collapseSpaces(text: String): String {
        val out = StringBuilder(text.length)
        var space = false
        for (c in text) {
            if (c.isWhitespace()) {
                space = true
            } else {
                if (space && out.isNotEmpty()) out.append(' ')
                space = false
                out.append(c)
            }
        }
        return out.toString()
    }

    private fun isTrimmable(c: Char) = c.isWhitespace() || c == '\uFEFF' || c == '\u200B'

    private fun isKept(s: String, i: Int): Boolean {
        val c = s[i]
        return when {
            c == '\t' -> true
            c < ' ' -> false
            c in '\u007F'..'\u009F' -> false
            c == '\uFEFF' || c == '\uFFFE' || c == '\uFFFF' -> false
            Character.isHighSurrogate(c) -> i + 1 < s.length && Character.isLowSurrogate(s[i + 1])
            Character.isLowSurrogate(c) -> i > 0 && Character.isHighSurrogate(s[i - 1])
            else -> true
        }
    }

    /** Escapes text for XML element content and attribute values. */
    fun appendXmlEscaped(out: StringBuilder, text: String): StringBuilder {
        for (i in text.indices) {
            when (val c = text[i]) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> if (c == '\n' || c == '\r' || isKept(text, i)) out.append(c)
            }
        }
        return out
    }

    fun escapeXml(text: String): String = appendXmlEscaped(StringBuilder(text.length + 16), text).toString()
}
