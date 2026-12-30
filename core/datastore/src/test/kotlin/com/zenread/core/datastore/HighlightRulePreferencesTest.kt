package com.zenread.core.datastore

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.HighlightPreset
import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleScope
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone
import org.junit.Assert.assertEquals
import org.junit.Test

class HighlightRulePreferencesTest {
    @Test
    fun emptyStoreHasEverythingOff() {
        assertEquals(HighlightRuleSettings(), HighlightRulePreferences.read(emptyPreferences()))
    }

    @Test
    fun settingsRoundTrip() {
        val settings = HighlightRuleSettings(
            dialogue = HighlightPreset(true, HighlightRuleStyle(HighlightRuleMark.BACKGROUND, HighlightRuleTone.PURPLE)),
            names = HighlightPreset(true, HighlightRuleStyle(HighlightRuleMark.UNDERLINE, HighlightRuleTone.RED)),
            rules = listOf(
                HighlightRule("1", "法宝", "飞剑，灵石", scope = HighlightRuleScope.BODY),
                HighlightRule(
                    "2", "", """第\d+层""", regex = true, enabled = false, scope = HighlightRuleScope.TITLE,
                    style = HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.TEAL),
                ),
            ),
        )
        val prefs = mutablePreferencesOf()
        HighlightRulePreferences.write(prefs, settings)
        assertEquals(settings, HighlightRulePreferences.read(prefs))
    }

    @Test
    fun unreadableValuesFallBackToTheDefaults() {
        val prefs = mutablePreferencesOf(
            booleanPreferencesKey("dialogue_enabled") to true,
            stringPreferencesKey("dialogue_style") to "SPARKLE/RED",
            stringPreferencesKey("user_rules") to "[{",
        )
        val settings = HighlightRulePreferences.read(prefs)
        assertEquals(HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.RED), settings.dialogue.style)
        assertEquals(emptyList<HighlightRule>(), settings.rules)
    }
}
