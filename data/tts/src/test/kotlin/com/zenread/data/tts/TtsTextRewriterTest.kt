package com.zenread.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsTextRewriterTest {
    private fun rule(pattern: String, replacement: String = "", regex: Boolean = false, enabled: Boolean = true) =
        TtsReplaceRule(id = pattern, pattern = pattern, replacement = replacement, regex = regex, enabled = enabled)

    private fun rewrite(text: String, vararg rules: TtsReplaceRule) = TtsTextRewriter(rules.toList()).rewrite(text)

    @Test
    fun `no rules or no match leaves the text and offsets alone`() {
        val none = rewrite("曾子曰")
        assertEquals("曾子曰", none.text)
        assertFalse(none.changed)
        val miss = rewrite("曾子曰", rule("孔子", "x"))
        assertFalse(miss.changed)
        assertEquals(2, miss.sourceOffset(2))
    }

    @Test
    fun `literal rules match special characters as text`() {
        assertEquals("a b", rewrite("a.*b", rule(".*", " ")).text)
        assertEquals("cost $5", rewrite("cost 5", rule("cost ", "cost $")).text)
    }

    @Test
    fun `regex rules expand groups`() {
        val result = rewrite("第12章 开始", rule("""第(\d+)章""", "Chapter $1.", regex = true))
        assertEquals("Chapter 12. 开始", result.text)
    }

    @Test
    fun `rules apply in order to the previous result`() {
        val result = rewrite("ABC", rule("A", "B"), rule("B", "C"))
        assertEquals("CCC", result.text)
    }

    @Test
    fun `disabled and invalid rules are skipped`() {
        val result = rewrite("abc", rule("a", "x", enabled = false), rule("(", "y", regex = true), rule("c", "z"))
        assertEquals("abz", result.text)
    }

    @Test
    fun `offsets map back to the original sentence`() {
        // "曾子曰：学" -> "增子曰：学": same length, same positions.
        val same = rewrite("曾子曰：学", rule("曾子", "增子"))
        assertEquals(4, same.sourceOffset(4))

        // Longer replacement: its characters point at the start of what it replaced.
        val longer = rewrite("Dr. Li said", rule("Dr.", "Doctor"))
        assertEquals("Doctor Li said", longer.text)
        assertEquals(0, longer.sourceOffset(3))
        assertEquals(4, longer.sourceOffset(7)) // "L"
        assertEquals(11, longer.sourceOffset(14)) // end

        // Deleted text: later characters still point at themselves.
        val shorter = rewrite("一***二", rule("***"))
        assertEquals("一二", shorter.text)
        assertEquals(4, shorter.sourceOffset(1)) // "二"
        assertEquals(5, shorter.sourceOffset(99)) // clamped to the end
    }

    @Test
    fun `offsets survive chained rules`() {
        val result = rewrite("xAy", rule("A", "BBB"), rule("y", ""))
        assertEquals("xBBB", result.text)
        assertEquals(1, result.sourceOffset(3))
        assertEquals(3, result.sourceOffset(4))
    }

    @Test
    fun `problem reports unusable patterns and group references`() {
        assertNotNull(rule("").problem())
        assertNotNull(rule("(", regex = true).problem())
        assertNotNull(rule("a", "$1", regex = true).problem())
        assertNotNull(rule("(?<n>a)", "\${m}", regex = true).problem())
        assertNull(rule("(?<n>a)", "\${n}", regex = true).problem())
        assertNull(rule("(", "$1").problem()) // literal: nothing to check
    }

    @Test
    fun `a replacement that only fails while matching leaves the text to the next rule`() {
        // Escapes the editor's check: three backslashes end in a dangling one.
        val result = rewrite("ab", rule("a", "\\\\\\", regex = true), rule("b", "c"))
        assertEquals("ac", result.text)
        assertTrue(result.changed)
    }
}
