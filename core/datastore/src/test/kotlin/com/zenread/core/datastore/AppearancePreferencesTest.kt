package com.zenread.core.datastore

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.zenread.core.model.AppearanceSettings
import com.zenread.core.model.DarkStyle
import com.zenread.core.model.HideableTab
import com.zenread.core.model.ThemeAccent
import com.zenread.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AppearancePreferencesTest {
    @Test
    fun emptyStoreGivesDefaults() {
        assertEquals(AppearanceSettings(), AppearancePreferences.read(emptyPreferences()))
    }

    @Test
    fun everySettingRoundTrips() {
        val variants = ThemeMode.entries.flatMap { mode ->
            ThemeAccent.entries.flatMap { accent ->
                listOf(true, false).flatMap { dynamic ->
                    DarkStyle.entries.map { style -> AppearanceSettings(mode, dynamic, accent, style) }
                }
            }
        }
        variants.forEach { settings ->
            val prefs = mutablePreferencesOf()
            AppearancePreferences.write(prefs, settings)
            assertEquals(settings, AppearancePreferences.read(prefs))
        }
    }

    @Test
    fun iconColorRoundTrips() {
        val prefs = mutablePreferencesOf()
        listOf(
            AppearanceSettings().withAccent(ThemeAccent.BLUE),
            AppearanceSettings().withIconFollowsAccent(false),
        ).forEach { settings ->
            AppearancePreferences.write(prefs, settings)
            assertEquals(settings, AppearancePreferences.read(prefs))
        }
    }

    @Test
    fun hiddenTabsRoundTripAndUnknownNamesAreDropped() {
        val prefs = mutablePreferencesOf()
        val settings = AppearanceSettings(hiddenTabs = setOf(HideableTab.FEEDS, HideableTab.STATS))
        AppearancePreferences.write(prefs, settings)
        assertEquals(setOf("FEEDS", "STATS"), prefs[stringSetPreferencesKey("hidden_tabs")])
        assertEquals(settings, AppearancePreferences.read(prefs))

        val withUnknown = mutablePreferencesOf(stringSetPreferencesKey("hidden_tabs") to setOf("NOTES", "SHOP"))
        assertEquals(setOf(HideableTab.NOTES), AppearancePreferences.read(withUnknown).hiddenTabs)
    }

    @Test
    fun storedNamesAreStable() {
        val prefs = mutablePreferencesOf()
        AppearancePreferences.write(prefs, AppearanceSettings(ThemeMode.DARK, false, ThemeAccent.ROSE, DarkStyle.AMOLED))
        assertEquals("DARK", prefs[stringPreferencesKey("theme_mode")])
        assertEquals("ROSE", prefs[stringPreferencesKey("accent")])
        assertEquals(false, prefs[booleanPreferencesKey("dynamic_color")])
        assertEquals("AMOLED", prefs[stringPreferencesKey("dark_style")])
    }

    @Test
    fun legacyPureBlackSwitchBecomesPureBlackStyle() {
        val prefs = mutablePreferencesOf(booleanPreferencesKey("pure_black") to true)
        val read = AppearancePreferences.read(prefs)
        assertEquals(DarkStyle.PURE_BLACK, read.darkStyle)

        AppearancePreferences.write(prefs, read.copy(darkStyle = DarkStyle.AMOLED))
        assertEquals(null, prefs[booleanPreferencesKey("pure_black")])
        assertEquals(DarkStyle.AMOLED, AppearancePreferences.read(prefs).darkStyle)
        assertEquals(
            DarkStyle.STANDARD,
            AppearancePreferences.read(mutablePreferencesOf(booleanPreferencesKey("pure_black") to false)).darkStyle,
        )
    }

    @Test
    fun unknownValuesFallBackToDefaults() {
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("theme_mode") to "SEPIA",
            stringPreferencesKey("accent") to "",
            stringPreferencesKey("dark_style") to "OLED",
        )
        val read = AppearancePreferences.read(prefs)
        assertEquals(ThemeMode.SYSTEM, read.themeMode)
        assertEquals(ThemeAccent.TEAL, read.accent)
        assertEquals(DarkStyle.STANDARD, read.darkStyle)
        assertEquals(true, read.dynamicColor)
    }
}
