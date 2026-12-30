package com.zenread.core.model

import java.util.regex.Matcher

/**
 * A rule for the text the reader shows (docs/text-rules.md): hide an ad, fix a typo, replace a
 * name. The book file and every saved position stay as they are; the page does the work
 * (`text-filter.js`).
 */
data class TextRule(
    val id: String,
    /** What to find: plain text, or a regular expression when [regex]. */
    val pattern: String,
    /** Shown instead of a match; empty hides it. With [regex], `$1` / `${name}` refer to groups. */
    val replacement: String = "",
    val regex: Boolean = false,
    /** Hides the whole paragraph around a match; [replacement] is not used. */
    val hideParagraph: Boolean = false,
    /** The reader's own name for the rule; may be blank. */
    val name: String = "",
    val enabled: Boolean = true,
    /** The only book the rule is for; null means every book. */
    val book: TextRuleBook? = null,
)

/** A book a rule belongs to. By file, so it survives deleting the book and importing it again. */
data class TextRuleBook(val fileHash: String, val title: String)

/** Why a rule cannot be used. */
sealed interface TextRuleProblem {
    data object Empty : TextRuleProblem
    data object TooLong : TextRuleProblem

    /** Not a valid regular expression; [message] is the engine's reason, in English. */
    data class Syntax(val message: String) : TextRuleProblem

    /** Valid here but not on the page, which uses JavaScript: [part] is the piece to avoid. */
    data class Unsupported(val part: String) : TextRuleProblem

    /** The replacement names a group the pattern does not have. */
    data class NoGroup(val group: String) : TextRuleProblem
}

object TextRules {
    /** The same limits as `TEXT_RULE_LIMITS` in `text-filter.js`. */
    const val MAX_RULES = 100
    const val MAX_PATTERN = 500
    const val MAX_REPLACEMENT = 200

    /** The rules at work in the book [fileHash], in order. */
    fun forBook(rules: List<TextRule>, fileHash: String): List<TextRule> =
        rules.filter { it.enabled && (it.book == null || it.book.fileHash == fileHash) }

    /** Why [rule] cannot be used, or null when it can. */
    fun problem(rule: TextRule): TextRuleProblem? {
        if (rule.pattern.isBlank()) return TextRuleProblem.Empty
        if (rule.pattern.length > MAX_PATTERN || rule.replacement.length > MAX_REPLACEMENT) return TextRuleProblem.TooLong
        if (!rule.regex) return null
        JavaScriptPattern.unsupported(rule.pattern)?.let { return TextRuleProblem.Unsupported(it) }
        val regex = try {
            Regex(JavaScriptPattern.translate(rule.pattern))
        } catch (e: IllegalArgumentException) {
            // PatternSyntaxException; the first line of its message, without the pattern again.
            return TextRuleProblem.Syntax(e.message.orEmpty().lineSequence().first())
        }
        if (rule.hideParagraph) return null
        val groups = regex.toPattern().matcher("").groupCount()
        val missing = TEMPLATE.findAll(rule.replacement).firstOrNull { reference ->
            val number = reference.groupValues[2]
            val name = reference.groupValues[3]
            (number.isNotEmpty() && number.toInt() > groups) || (name.isNotEmpty() && "(?<$name>" !in rule.pattern)
        }
        return missing?.let { TextRuleProblem.NoGroup(it.value) }
    }

    /**
     * [text] as the page would show it, one paragraph per line, for the editor's preview. The page
     * itself uses `matchTextRules` in `text-filter.js`; both are checked against
     * `reader/engine/src/test/resources/text-rules.json`.
     *
     * A regular expression can take for ever: call it where that does no harm.
     */
    fun preview(text: String, rules: List<TextRule>): String {
        val usable = rules.filter { it.enabled && problem(it) == null }.map { it to toRegex(it) }
        return text.lines().mapNotNull { show(it, usable) }.joinToString("\n")
    }

    private fun toRegex(rule: TextRule): Regex =
        if (rule.regex) {
            Regex(JavaScriptPattern.translate(rule.pattern))
        } else {
            Regex(rule.pattern.trim().split(WHITE_SPACE).joinToString(JavaScriptPattern.SPACE) { Regex.escape(it) })
        }

    /** One paragraph, or null when it is hidden. */
    private fun show(line: String, rules: List<Pair<TextRule, Regex>>): String? {
        val lead = line.length - line.trimStart().length
        val body = line.trim()
        val cuts = mutableListOf<Pair<IntRange, String>>()
        for ((rule, regex) in rules) {
            // Java's matcher, because Kotlin's MatchResult cannot look up a group by name on Android.
            val matcher = regex.toPattern().matcher(body)
            while (matcher.find()) {
                if (matcher.start() == matcher.end()) continue
                if (rule.hideParagraph) return null
                // Every rule sees the original text; the earlier rule keeps what it matched.
                val found = matcher.start() until matcher.end()
                if (cuts.any { (range, _) -> found.first <= range.last && range.first <= found.last }) continue
                cuts += found to if (rule.regex) expand(rule.replacement, matcher) else rule.replacement
            }
        }
        if (cuts.isEmpty()) return line
        val out = StringBuilder(line.substring(0, lead))
        var at = 0
        for ((range, replacement) in cuts.sortedBy { it.first.first }) {
            out.append(body, at, range.first).append(replacement)
            at = range.last + 1
        }
        out.append(body, at, body.length).append(line.substring(lead + body.length))
        return out.toString().takeIf { it.isNotBlank() }
    }

    private fun expand(template: String, match: Matcher): String = TEMPLATE.replace(template) { reference ->
        val (escaped, number, name) = reference.destructured
        when {
            number.isNotEmpty() -> match.group(number.toInt()).orEmpty()
            name.isNotEmpty() -> match.group(name).orEmpty()
            else -> escaped
        }
    }

    /** `\x`, `$1`, `${name}`: groups 1, 2 and 3. */
    private val TEMPLATE = Regex("""\\([\s\S])|\$(\d)|\$\{(\w+)\}""")
    private val WHITE_SPACE = Regex("""[\s\u00a0\u3000\ufeff\u1680\u2000-\u200a\u2028\u2029\u202f\u205f]+""")
}

/**
 * The page matches with JavaScript's regular expressions, the editor's check and preview with
 * Java's. This keeps them alike: [translate] spells out the classes that differ (`\w`, `\s`, `\b`
 * depend on the platform for Chinese text and wide spaces), [unsupported] finds what only Java knows.
 */
internal object JavaScriptPattern {
    private const val WORD = "A-Za-z0-9_"
    private const val SPACES = """\s\u00a0\u3000\ufeff\u1680\u2000-\u200a\u2028\u2029\u202f\u205f"""
    const val SPACE = "[$SPACES]+"

    private val classes = mapOf('w' to WORD, 'd' to "0-9", 's' to SPACES)

    fun translate(pattern: String): String {
        val out = StringBuilder()
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\' && i + 1 < pattern.length) {
                val next = pattern[i + 1]
                val chars = classes[next.lowercaseChar()]
                when {
                    chars != null && next.isLowerCase() -> out.append(if (inClass) chars else "[$chars]")
                    chars != null -> out.append("[^").append(chars).append(']')
                    next == 'b' && !inClass -> out.append("(?:(?<=[$WORD])(?![$WORD])|(?<![$WORD])(?=[$WORD]))")
                    next == 'B' && !inClass -> out.append("(?:(?<=[$WORD])(?=[$WORD])|(?<![$WORD])(?![$WORD]))")
                    else -> out.append(c).append(next)
                }
                i += 2
                continue
            }
            if (c == '[' && !inClass) inClass = true else if (c == ']') inClass = false
            out.append(c)
            i++
        }
        return out.toString()
    }

    private val JAVA_ONLY_ESCAPES = "QEAZzGhHRXNae".toSet()

    fun unsupported(pattern: String): String? {
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            val rest = pattern.substring(i, minOf(pattern.length, i + 3))
            when {
                c == '\\' -> {
                    val next = pattern.getOrNull(i + 1)
                    if (next in JAVA_ONLY_ESCAPES || rest == "\\x{") return pattern.substring(i, minOf(pattern.length, i + 2))
                    i += 2
                    // A quantifier after an escape is checked on the next turn like any other.
                    continue
                }
                inClass -> if (c == ']') inClass = false else if (c == '[' || rest.startsWith("&&")) return rest.take(2)
                c == '[' -> inClass = true
                rest == "(?>" -> return rest
                rest.startsWith("(?") && rest.length == 3 && (rest[2].isLetter() || rest[2] == '-' || rest[2] == '#') -> return rest
                // `a++`, `a*+`, `a?+`, `a{2}+`: possessive.
                c in "*+?}" && pattern.getOrNull(i + 1) == '+' -> return pattern.substring(i, i + 2)
            }
            i++
        }
        return null
    }
}
