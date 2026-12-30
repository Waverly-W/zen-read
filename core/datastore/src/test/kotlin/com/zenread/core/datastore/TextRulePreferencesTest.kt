package com.zenread.core.datastore

import com.zenread.core.model.ChapterRule
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRuleBook
import com.zenread.core.model.TextRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRulePreferencesTest {
    private fun rules(vararg ids: String) = ids.map { TextRule(id = it, pattern = it) }
    private fun List<TextRule>.ids() = joinToString("") { it.id }

    @Test
    fun rulesRoundTripInOrder() {
        val prefs = mutablePreferencesOf()
        val rules = listOf(
            TextRule("1", "a(b)", "\$1", regex = true, name = "n", enabled = false, book = TextRuleBook("hash", "书")),
            TextRule("2", "广告", hideParagraph = true),
        )
        TextRulePreferences.write(prefs, rules)
        assertEquals(rules, TextRulePreferences.read(prefs))
        TextRulePreferences.write(prefs, emptyList())
        assertTrue(prefs.asMap().isEmpty())
    }

    @Test
    fun missingOrBrokenStoreHasNoRules() {
        assertTrue(TextRulePreferences.read(emptyPreferences()).isEmpty())
        assertTrue(TextRulePreferences.read(mutablePreferencesOf(stringPreferencesKey("rules") to "{")).isEmpty())
    }

    @Test
    fun savingReplacesOrAppendsUpToTheLimit() {
        val edited = TextRule("b", "new")
        assertEquals(listOf("a", "new", "c"), TextRuleList.save(rules("a", "b", "c"), edited).map { it.pattern })
        assertEquals("abcd", TextRuleList.save(rules("a", "b", "c"), TextRule("d", "d")).ids())
        val full = List(TextRules.MAX_RULES) { TextRule("$it", "x") }
        assertEquals(full, TextRuleList.save(full, TextRule("more", "x")))
    }

    @Test
    fun movingTakesTheOtherRulesPlace() {
        assertEquals("bca", TextRuleList.move(rules("a", "b", "c"), "a", "c").ids())
        assertEquals("cab", TextRuleList.move(rules("a", "b", "c"), "c", "a").ids())
        assertEquals("abc", TextRuleList.move(rules("a", "b", "c"), "a", "gone").ids())
    }

    @Test
    fun undoPutsTheRuleBack() {
        assertEquals("abc", TextRuleList.restore(rules("a", "c"), TextRule("b", "b"), "c").ids())
        assertEquals("acb", TextRuleList.restore(rules("a", "c"), TextRule("b", "b"), null).ids())
        assertEquals("ab", TextRuleList.restore(rules("a", "b"), TextRule("b", "b"), "a").ids())
    }

    @Test
    fun `rules of a book follow it to a new file`() {
        val book = TextRuleBook("old", "书")
        val rules = listOf(TextRule("a", "a", book = book), TextRule("b", "b"), TextRule("c", "c", book = TextRuleBook("other", "别的")))
        assertEquals(
            listOf("new", null, "other"),
            TextRuleList.moveBook(rules, "old", "new").map { it.book?.fileHash },
        )
    }

    @Test
    fun `chapter rules round trip`() {
        val prefs = mutablePreferencesOf()
        val rules = listOf(ChapterRule.Custom("1", "夜", "^第.夜$"), ChapterRule.Custom("2", "", "\"x\""))
        ChapterRulePreferences.write(prefs, rules)
        assertEquals(rules, ChapterRulePreferences.read(prefs))
        ChapterRulePreferences.write(prefs, emptyList())
        assertEquals(emptyList<ChapterRule.Custom>(), ChapterRulePreferences.read(prefs))
    }
}
