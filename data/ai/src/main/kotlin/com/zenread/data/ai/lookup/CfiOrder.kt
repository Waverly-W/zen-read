package com.zenread.data.ai.lookup

/**
 * Reading-order comparison of EPUB CFIs, mirroring foliate-js `epubcfi.js` `compare`: a range
 * CFI compares by its start, steps compare by index, the character offset only at the last step,
 * and a path that is a prefix of another comes first. Assertions (`[id]`), temporal (`~`) and
 * spatial (`@`) parts are ignored. Pure; the spoiler guard depends on it, so it fails closed:
 * an unparseable CFI yields null and callers treat that as "not before".
 */
object CfiOrder {
    /** One step: `/index` with an optional `:offset`. */
    data class Step(val index: Int, val offset: Int?)

    /** Steps of each indirection part (split at `!`). */
    data class Path(val parts: List<List<Step>>)

    /** Negative when [a] comes before [b], 0 when equal, positive after; null if either is invalid. */
    fun compare(a: String, b: String): Int? {
        val pa = parse(a) ?: return null
        val pb = parse(b) ?: return null
        return compare(pa, pb)
    }

    /**
     * [compare] against an already parsed [b], for comparing many CFIs with one boundary
     * without parsing it each time.
     */
    fun compare(a: String, b: Path): Int? = parse(a)?.let { compare(it, b) }

    /** True only when [cfi] is known to come strictly before [boundary]. */
    fun isBefore(cfi: String, boundary: String): Boolean = (compare(cfi, boundary) ?: return false) < 0

    /** [isBefore] with a parsed boundary. */
    fun isBefore(cfi: String, boundary: Path): Boolean = (compare(cfi, boundary) ?: return false) < 0

    fun compare(a: Path, b: Path): Int {
        for (i in 0 until maxOf(a.parts.size, b.parts.size)) {
            val p = a.parts.getOrNull(i) ?: return -1
            val q = b.parts.getOrNull(i) ?: return 1
            val last = maxOf(p.size, q.size) - 1
            for (j in 0..last) {
                val x = p.getOrNull(j) ?: return -1
                val y = q.getOrNull(j) ?: return 1
                if (x.index != y.index) return x.index.compareTo(y.index)
                if (j == last) {
                    val byOffset = (x.offset ?: 0).compareTo(y.offset ?: 0)
                    if (byOffset != 0) return byOffset
                }
            }
        }
        return 0
    }

    /** Parses `epubcfi(…)`; a range is collapsed to its start. Null when malformed. */
    fun parse(cfi: String): Path? {
        val trimmed = cfi.trim()
        if (!trimmed.startsWith("epubcfi(") || !trimmed.endsWith(")")) return null
        val body = trimmed.substring("epubcfi(".length, trimmed.length - 1)
        val commas = splitUnescaped(body, ',')
        val point = when (commas.size) {
            1 -> commas[0]
            3 -> commas[0] + commas[1]
            else -> return null
        }
        val parts = splitUnescaped(point, '!').map { parseSteps(it) ?: return null }
        if (parts.isEmpty() || parts.any { it.isEmpty() }) return null
        return Path(parts)
    }

    private fun parseSteps(text: String): List<Step>? {
        val steps = mutableListOf<Step>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '/') return null
            i++
            val start = i
            while (i < text.length && text[i].isDigit()) i++
            if (i == start) return null
            val index = text.substring(start, i).toIntOrNull() ?: return null
            var offset: Int? = null
            while (i < text.length && text[i] != '/') {
                when (text[i]) {
                    '[' -> i = skipBracket(text, i) ?: return null
                    ':' -> {
                        val from = ++i
                        while (i < text.length && text[i].isDigit()) i++
                        offset = text.substring(from, i).toIntOrNull() ?: return null
                    }
                    // Temporal / spatial parts are not compared; skip them whole.
                    '~', '@' -> {
                        i++
                        while (i < text.length && text[i] != '/' && text[i] != '[') i++
                    }
                    else -> return null
                }
            }
            steps += Step(index, offset)
        }
        return steps
    }

    /** Index just after the `]` closing the bracket at [open], honouring `^` escapes. */
    private fun skipBracket(text: String, open: Int): Int? {
        var i = open + 1
        while (i < text.length) {
            when (text[i]) {
                '^' -> i += 2
                ']' -> return i + 1
                else -> i++
            }
        }
        return null
    }

    private fun splitUnescaped(text: String, separator: Char): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        var depth = 0
        for (ch in text) {
            when {
                escaped -> { current.append(ch); escaped = false }
                ch == '^' -> { current.append(ch); escaped = true }
                ch == '[' -> { depth++; current.append(ch) }
                ch == ']' -> { depth = (depth - 1).coerceAtLeast(0); current.append(ch) }
                ch == separator && depth == 0 -> { parts += current.toString(); current.clear() }
                else -> current.append(ch)
            }
        }
        parts += current.toString()
        return parts
    }
}
