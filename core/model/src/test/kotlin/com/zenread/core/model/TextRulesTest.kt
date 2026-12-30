package com.zenread.core.model

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRulesTest {
    private fun rule(pattern: String, replacement: String = "", regex: Boolean = false, paragraph: Boolean = false) =
        TextRule(id = "1", pattern = pattern, replacement = replacement, regex = regex, hideParagraph = paragraph)

    /** The editor's preview shows what the page does; `text-rules.mjs` checks the page's side. */
    @Test
    fun `preview matches the vectors shared with the page`() {
        val file = File("../../reader/engine/src/test/resources/text-rules.json")
        val cases = (MiniJson(file.readText()).parse() as Map<*, *>)["cases"] as List<*>
        assertTrue(cases.size > 20)
        for (case in cases.map { it as Map<*, *> }) {
            val rules = (case["rules"] as List<*>).map { it as Map<*, *> }.map {
                rule(
                    pattern = it["pattern"] as String,
                    replacement = it["replacement"] as? String ?: "",
                    regex = it["regex"] == true,
                    paragraph = it["paragraph"] == true,
                ).copy(enabled = it["enabled"] != false)
            }
            for (each in rules) assertNull(case["name"] as String, TextRules.problem(each))
            assertEquals(case["name"] as String, case["expected"], TextRules.preview(case["text"] as String, rules))
        }
    }

    @Test
    fun `rules are checked before they are saved`() {
        assertEquals(TextRuleProblem.Empty, TextRules.problem(rule(" ")))
        assertEquals(TextRuleProblem.TooLong, TextRules.problem(rule("x".repeat(TextRules.MAX_PATTERN + 1))))
        assertEquals(TextRuleProblem.TooLong, TextRules.problem(rule("x", "y".repeat(TextRules.MAX_REPLACEMENT + 1))))
        assertTrue(TextRules.problem(rule("(", regex = true)) is TextRuleProblem.Syntax)
        assertNull(TextRules.problem(rule("(")))
        assertEquals(TextRuleProblem.NoGroup("$2"), TextRules.problem(rule("(a)", "$1$2", regex = true)))
        assertEquals(TextRuleProblem.NoGroup("\${b}"), TextRules.problem(rule("(?<a>a)", "\${a}\${b}", regex = true)))
        assertNull(TextRules.problem(rule("(?<a>a)", "\${a}$1$0\\$9", regex = true)))
    }

    @Test
    fun `what only Java understands is refused`() {
        val refused = mapOf(
            "a++" to "++", "a{2}+" to "}+", "(?>a)" to "(?>", "(?i)a" to "(?i", "\\Qa\\E" to "\\Q", "\\Aa" to "\\A",
            "[a&&b]" to "&&", "[[a]b]" to "[a", "\\h" to "\\h",
        )
        for ((pattern, part) in refused) {
            assertEquals(pattern, TextRuleProblem.Unsupported(part), TextRules.problem(rule(pattern, regex = true)))
        }
        for (pattern in listOf("a+?", "(?:a)+", "(?=a)", "(?<=a)b", "(?<n>a)", "\\++", "[+*]+", "[^\\]]+", "第[一二三]+章"))
            assertNull(pattern, TextRules.problem(rule(pattern, regex = true)))
    }

    @Test
    fun `a book gets the rules for all books and its own`() {
        val all = rule("a").copy(id = "all")
        val own = rule("b").copy(id = "own", book = TextRuleBook("h1", "One"))
        val other = rule("c").copy(id = "other", book = TextRuleBook("h2", "Two"))
        val off = rule("d").copy(id = "off", enabled = false)
        assertEquals(listOf(own, all), TextRules.forBook(listOf(own, off, all, other), "h1"))
        assertEquals(listOf(all), TextRules.forBook(listOf(own, off, all, other), ""))
    }
}

/** Just enough JSON for the vector file: this module has no JSON library. */
private class MiniJson(private val text: String) {
    private var at = 0

    fun parse(): Any? {
        skip()
        return when (text[at]) {
            '{' -> buildMap { items('}') { val key = string(); skip(); at++; put(key, parse()) } }
            '[' -> buildList { items(']') { add(parse()) } }
            '"' -> string()
            else -> text.substring(at).takeWhile { it.isLetterOrDigit() }.also { at += it.length }.toBooleanStrict()
        }
    }

    private fun items(end: Char, item: () -> Unit) {
        at++
        while (true) {
            skip()
            when (text[at]) {
                end -> { at++; return }
                ',' -> at++
                else -> item()
            }
        }
    }

    private fun string(): String = buildString {
        at++
        while (text[at] != '"') {
            val escaped = text[at] == '\\'
            if (escaped) at++
            append(if (escaped && text[at] == 'n') '\n' else text[at])
            at++
        }
        at++
    }

    private fun skip() {
        while (text[at].isWhitespace()) at++
    }
}
