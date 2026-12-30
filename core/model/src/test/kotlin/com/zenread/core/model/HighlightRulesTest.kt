package com.zenread.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HighlightRulesTest {
    private fun rule(id: String, pattern: String = id) = HighlightRule(id = id, name = "", pattern = pattern)

    @Test
    fun `everything is off by default`() {
        assertEquals(0, HighlightRuleSettings().enabledCount)
    }

    @Test
    fun `keywords are split, trimmed and distinct`() {
        assertEquals(listOf("灵石", "飞剑", "New York"), rule("a", " 灵石，飞剑、\n灵石,, New York ").keywords)
        assertEquals(emptyList<String>(), rule("a", " ，、\n").keywords)
    }

    @Test
    fun `saving replaces in place and stops at the limit`() {
        var settings = HighlightRuleSettings()
        repeat(HighlightRuleSettings.MAX_RULES) { settings = settings.withRule(rule("$it")) }
        assertSame(settings, settings.withRule(rule("extra")))
        val edited = settings.withRule(rule("3", "x"))
        assertEquals("x", edited.rules[3].pattern)
        assertEquals(HighlightRuleSettings.MAX_RULES, edited.rules.size)
    }

    @Test
    fun `a deleted rule goes back to its place`() {
        val settings = HighlightRuleSettings(rules = listOf(rule("a"), rule("b"), rule("c")))
        assertEquals(settings, settings.withoutRule("b").restored(rule("b"), 1))
        assertSame(settings, settings.restored(rule("b"), 0))
    }
}
