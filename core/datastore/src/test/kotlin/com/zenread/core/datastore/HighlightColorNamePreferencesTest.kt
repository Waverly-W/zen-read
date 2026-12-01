package com.zenread.core.datastore

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Test

class HighlightColorNamePreferencesTest {
    @Test
    fun emptyStoreHasNoNames() {
        assertEquals(emptyMap<String, String>(), HighlightColorNamePreferences.read(emptyPreferences()))
    }

    @Test
    fun namesRoundTripByUpperCaseHex() {
        val prefs = mutablePreferencesOf()
        HighlightColorNamePreferences.write(prefs, "f6c945", "  金句 ")
        HighlightColorNamePreferences.write(prefs, "7CCB8B", "Ideas")
        assertEquals(mapOf("F6C945" to "金句", "7CCB8B" to "Ideas"), HighlightColorNamePreferences.read(prefs))
    }

    @Test
    fun blankNameClearsAndBadInputIsIgnored() {
        val prefs = mutablePreferencesOf()
        HighlightColorNamePreferences.write(prefs, "F6C945", "Quotes")
        HighlightColorNamePreferences.write(prefs, "F6C945", "  ")
        HighlightColorNamePreferences.write(prefs, "#nothex", "x")
        prefs[stringPreferencesKey("other")] = "ignored"
        assertEquals(emptyMap<String, String>(), HighlightColorNamePreferences.read(prefs))
        HighlightColorNamePreferences.write(prefs, "62B0F0", "x".repeat(50))
        assertEquals(HighlightColorNamePreferences.MAX_LENGTH, HighlightColorNamePreferences.read(prefs).getValue("62B0F0").length)
    }
}
