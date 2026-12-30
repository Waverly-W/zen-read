package com.zenread.feature.reader.highlightrules

import com.zenread.core.model.HighlightPreset
import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleScope
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone
import com.zenread.data.ai.lookup.GlossaryEntry
import com.zenread.data.ai.lookup.GlossaryKind
import com.zenread.data.ai.lookup.SavedGlossary
import com.zenread.reader.engine.HighlightRulePatterns
import com.zenread.reader.engine.PageHighlightRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightRuleCompilerTest {
    private val style = HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.BLUE)
    private val on = HighlightPreset(true, style)

    private fun person(name: String) = GlossaryEntry(name, GlossaryKind.CHARACTER, "")

    private fun glossary(cfi: String, fraction: Float, vararg names: String) =
        SavedGlossary(1, cfi, fraction, names.map(::person), createdAt = 0)

    private fun rule(id: Int, pattern: String, regex: Boolean = false, scope: HighlightRuleScope = HighlightRuleScope.ALL) =
        HighlightRule("$id", "", pattern, regex, style, scope)

    @Test
    fun `the defaults compile to nothing`() {
        val names = GlossaryNames(listOf("林远"), "epubcfi(/6/2!/4)", 0f)
        assertEquals(emptyList<PageHighlightRule>(), HighlightRuleCompiler.compile(HighlightRuleSettings(), names, dark = false))
    }

    @Test
    fun `rules run in order and names start at their glossary`() {
        val settings = HighlightRuleSettings(
            dialogue = on, names = on, authorNotes = on,
            rules = listOf(
                rule(1, "飞剑，灵石", scope = HighlightRuleScope.TITLE),
                rule(2, """第\d+层""", regex = true, scope = HighlightRuleScope.BODY),
                rule(3, " ， "),
                rule(4, "x").copy(enabled = false),
            ),
        )
        val rules = HighlightRuleCompiler.compile(settings, GlossaryNames(listOf("林远"), "epubcfi(/6/2!/4)", 0f), dark = false)
        assertEquals(
            listOf(HighlightRulePatterns.AUTHOR_NOTES, HighlightRulePatterns.DIALOGUE, "林远", "飞剑|灵石", """第\d+层"""),
            rules.map { it.pattern },
        )
        assertEquals(listOf("body", "body", "all", "title", "body"), rules.map { it.scope })
        assertEquals(listOf(null, null, "epubcfi(/6/2!/4)", null, null), rules.map { it.from })
        assertTrue(rules.all { it.css == "color:#1F4FA3" })
        // No glossary: no names, everything else stays.
        assertEquals(4, HighlightRuleCompiler.compile(settings, null, dark = true).size)
    }

    @Test
    fun `everything at once fits the page's limit`() {
        val settings = HighlightRuleSettings(
            dialogue = on, names = on, authorNotes = on,
            rules = List(HighlightRuleSettings.MAX_RULES) { rule(it, "词$it") },
        )
        val names = GlossaryNames(List(4000) { "人物名字$it" }, "epubcfi(/6/2!/4)", 0f)
        val rules = HighlightRuleCompiler.compile(settings, names, dark = false)
        assertEquals(PageHighlightRule.MAX_RULES, rules.size)
        assertEquals("词19", rules.last().pattern.substringAfter("(?:").substringBefore(")").ifEmpty { rules.last().pattern })
        assertTrue(rules.all { it.pattern.length <= HighlightRulePatterns.MAX_LENGTH })
    }

    @Test
    fun `problems are found without the page`() {
        assertEquals(HighlightRuleProblem.EMPTY, HighlightRuleCompiler.problem(rule(1, " 、\n")))
        assertEquals(HighlightRuleProblem.EMPTY, HighlightRuleCompiler.problem(rule(1, " ", regex = true)))
        assertEquals(HighlightRuleProblem.TOO_LONG, HighlightRuleCompiler.problem(rule(1, "长".repeat(513))))
        assertNull(HighlightRuleCompiler.problem(rule(1, "长".repeat(512))))
    }

    @Test
    fun `never uses a glossary built past the position`() {
        val saved = listOf(
            glossary("epubcfi(/6/4!/4/2)", 0.1f, "早期人物"),
            glossary("epubcfi(/6/20!/4/2)", 0.5f, "后期人物"),
        )
        assertEquals(listOf("后期人物"), GlossaryNames.choose(saved, "epubcfi(/6/20!/4/2)", 0.5f)?.names)
        val earlier = GlossaryNames.choose(saved, "epubcfi(/6/18!/4/2)", 0.45f)
        assertEquals(listOf("早期人物"), earlier?.names)
        assertEquals("epubcfi(/6/4!/4/2)", earlier?.boundaryCfi)
        assertNull(GlossaryNames.choose(saved, "epubcfi(/6/2!/4/2)", 0.05f))
        assertNull(GlossaryNames.choose(saved, "not a cfi", 0.9f))
    }

    @Test
    fun `only people, with alternatives and parts split`() {
        val entries = listOf(
            person("宝玉/贾宝玉"), person("林远（主角）"), person("伊丽莎白·班内特"), person("J·K·罗琳"),
            person("Mr. Darcy"), person("王"), person("林远"),
            GlossaryEntry("青云门", GlossaryKind.ORGANIZATION, ""), GlossaryEntry("长安", GlossaryKind.PLACE, ""),
        )
        assertEquals(
            listOf("宝玉", "贾宝玉", "林远", "伊丽莎白·班内特", "伊丽莎白", "班内特", "J·K·罗琳", "罗琳", "Mr. Darcy"),
            GlossaryNames.of(entries),
        )
    }
}
