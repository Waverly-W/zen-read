package com.zenread.reader.comic

import java.math.BigDecimal

/**
 * Comic page locations (docs/comic-reader.md §9.1), compatible with the WebView reader's
 * `comicPageCFI` / `makeComicPageResolver` in `comic-book.js`:
 *
 * ```
 * epubcfi(/6/8[Vol 1/004.jpg])          page 3 (0-based), file Vol 1/004.jpg
 * epubcfi(/6/8[Vol 1/004.jpg]@0:37.5)   37.5 % down that page in the webtoon mode
 * epubcfi(/6/8)                         page 3 in the 0.6.x (legacy) page order
 * ```
 *
 * The tokenizer is a port of foliate-js `epubcfi.js`, so anything that parses there parses
 * the same way here.
 */
object ComicLocations {
    /** `epubcfi(/6/{2(page+1)}[name])`, plus `@0:offset` (clamped to 0–100) when [offset] is set. */
    fun encode(page: Int, name: String, offset: Float? = null): String {
        val spatial = offset?.takeIf { it.isFinite() }?.let { "@0:" + formatNumber(it.coerceIn(0f, 100f)) }.orEmpty()
        return "epubcfi(/6/${(page + 1) * 2}[${escape(name)}]$spatial)"
    }

    fun encode(location: ComicLocation): String =
        if (location.name == null) {
            "epubcfi(/6/${(location.page + 1) * 2})"
        } else {
            encode(location.page, location.name, location.offset)
        }

    /** Escapes `^ [ ] ( ) , ; =` with `^`, as CFI requires inside `[…]`. */
    fun escape(value: String): String = buildString(value.length) {
        for (c in value) {
            if (c in SPECIAL) append('^')
            append(c)
        }
    }

    /**
     * The page, file name and webtoon offset written in [cfi], or null when it has no
     * whole page number. [ComicLocation.page] is as written: it may be out of range.
     */
    fun parse(cfi: String): ComicLocation? {
        val step = lastStep(cfi) ?: return null
        val page = pageOf(step) ?: return null
        return ComicLocation(page, step.id, step.offset)
    }

    /**
     * Resolves a saved location to a page of [pages] (the current order) exactly like
     * `makeComicPageResolver`:
     * - a named location goes to its file when it is still a page, else to its step index;
     * - an unnamed (legacy) location maps its step index through [legacy] to a file name,
     *   then forward to the first legacy name that is still a page;
     * - an out-of-range index is clamped; anything unparsable is page 0.
     *
     * The result carries the page's current name. The webtoon offset is kept unless the
     * location named a file that is no longer a page (the offset would belong to another page).
     */
    fun resolve(cfi: String?, pages: List<String>, legacy: List<String>): ComicLocation =
        resolve(cfi, pages) { legacy }

    /** [resolve] with [legacy] asked for only when the location is an unnamed (pre-0.7) one. */
    fun resolve(cfi: String?, pages: List<String>, legacy: () -> List<String>): ComicLocation {
        fun at(index: Int, offset: Float? = null) = ComicLocation(index, pages.getOrNull(index), offset)
        val step = cfi?.let(::lastStep) ?: return at(0)
        val index = pageOf(step)
        // Like the JS Map: with duplicate names, the last page of that name wins.
        val indexOf = HashMap<String, Int>(pages.size * 2).apply { pages.forEachIndexed { i, name -> put(name, i) } }
        if (!step.id.isNullOrEmpty()) {
            val named = indexOf[step.id]
            if (named != null) return at(named, step.offset)
        } else if (index != null) {
            val legacyNames = legacy()
            for (i in maxOf(0, index) until legacyNames.size) {
                val current = indexOf[legacyNames[i]]
                if (current != null) return at(current, step.offset)
            }
        }
        if (index == null) return at(0)
        val clamped = maxOf(0, minOf(pages.size - 1, index))
        return at(clamped, step.offset.takeIf { step.id.isNullOrEmpty() })
    }

    private const val SPECIAL = "^[](),;="

    /** The last step of the first local path (before any `!` or `,`). */
    private class Step(val index: Double, val id: String?, val offset: Float?)

    /** `fake.toIndex`: step index / 2 − 1, when that is a whole number. */
    private fun pageOf(step: Step): Int? {
        val page = step.index / 2 - 1
        if (page.isNaN() || page.isInfinite() || page != Math.floor(page)) return null
        return page.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
    }

    private fun lastStep(cfi: String): Step? {
        val tokens = tokenize(unwrap(cfi))
        val local = tokens.takeWhile { it.type != "!" && it.type != "," }
        // Port of the `parser` in epubcfi.js; a token before the first step makes it throw.
        var index: Double? = null
        var id: String? = null
        var spatial = mutableListOf<Double>()
        var state: String? = null
        for (token in local) {
            if (token.type == "/") {
                index = token.number
                id = null
                spatial = mutableListOf()
            } else {
                if (index == null) return null
                when (token.type) {
                    "@" -> spatial += token.number
                    "[" -> {
                        if (state == "/" && !token.text.isNullOrEmpty()) {
                            id = token.text
                        } else {
                            continue
                        }
                    }
                }
            }
            state = token.type
        }
        index ?: return null
        val offset = spatial.getOrNull(1)?.takeIf { !it.isNaN() }?.toFloat()
        return Step(index, id, offset)
    }

    private fun unwrap(cfi: String): String {
        if (cfi.startsWith("epubcfi(") && cfi.endsWith(")") && cfi.length >= 9 && '\n' !in cfi) {
            return cfi.substring(8, cfi.length - 1)
        }
        return cfi
    }

    private class Token(val type: String, val number: Double = Double.NaN, val text: String? = null)

    /** Port of `tokenizer` in epubcfi.js (only the tokens a path needs are kept apart). */
    private fun tokenize(input: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var state: String? = null
        var escape = false
        val value = StringBuilder()
        fun push(token: Token) {
            tokens += token
            state = null
            value.setLength(0)
        }
        fun cat(c: String) {
            value.append(c)
            escape = false
        }
        fun number() = value.toString().toDoubleOrNull() ?: Double.NaN
        val chars = input.trim().codePoints().toArray().map { String(Character.toChars(it)) } + ""
        for (char in chars) {
            if (char == "^" && !escape) {
                escape = true
                continue
            }
            val s = state
            if (s == "!") {
                push(Token("!"))
            } else if (s == ",") {
                push(Token(","))
            } else if (s == "/" || s == ":") {
                if (char.isDigit()) {
                    cat(char)
                    continue
                } else {
                    push(Token(s, parseIntLike(value.toString())))
                }
            } else if (s == "~") {
                if (char.isDigit() || char == ".") {
                    cat(char)
                    continue
                } else {
                    push(Token("~", parseFloatLike(value.toString())))
                }
            } else if (s == "@") {
                if (char == ":") {
                    push(Token("@", parseFloatLike(value.toString())))
                    state = "@"
                    continue
                }
                if (char.isDigit() || char == ".") {
                    cat(char)
                    continue
                } else {
                    push(Token("@", parseFloatLike(value.toString())))
                }
            } else if (s == "[") {
                if (char == ";" && !escape) {
                    push(Token("[", text = value.toString()))
                    state = ";"
                } else if (char == "," && !escape) {
                    push(Token("[", text = value.toString()))
                    state = "["
                } else if (char == "]" && !escape) {
                    push(Token("[", text = value.toString()))
                } else {
                    cat(char)
                }
                continue
            } else if (s != null && s.startsWith(";")) {
                if (char == "=" && !escape) {
                    state = ";$value"
                    value.setLength(0)
                } else if (char == ";" && !escape) {
                    push(Token(s, text = value.toString()))
                    state = ";"
                } else if (char == "]" && !escape) {
                    push(Token(s, text = value.toString()))
                } else {
                    cat(char)
                }
                continue
            }
            if (char == "/" || char == ":" || char == "~" || char == "@" ||
                char == "[" || char == "!" || char == ","
            ) {
                state = char
            }
        }
        return tokens
    }

    // The tokenizer only collects ASCII digits (and dots for floats), so these mirror
    // JavaScript's parseInt / parseFloat on what it collects.
    private fun String.isDigit() = length == 1 && this[0] in '0'..'9'

    private fun parseIntLike(digits: String): Double = digits.toDoubleOrNull() ?: Double.NaN

    private fun parseFloatLike(text: String): Double {
        val match = Regex("""^\d*\.?\d*""").find(text)?.value.orEmpty()
        return if (match.isEmpty() || match == ".") Double.NaN else match.toDouble()
    }

    /** JavaScript number formatting for 0–100: `50`, `37.5`, never `5.0E-4`. */
    private fun formatNumber(value: Float): String =
        BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
}
