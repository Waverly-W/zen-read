package com.zenread.core.datastore

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.ChineseConversion
import com.zenread.core.model.ColumnLayout
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderDisplayPreferencesTest {
    @Test
    fun emptyStoreGivesDefaults() {
        val read = ReaderDisplayPreferences.read(emptyPreferences(), ReaderSettings())
        assertEquals(ChineseConversion.OFF, read.chineseConversion)
        assertEquals(ColumnLayout.AUTO, read.columnLayout)
    }

    @Test
    fun everyValueRoundTrips() {
        ChineseConversion.entries.forEach { conversion ->
            ColumnLayout.entries.forEach { layout ->
                val settings = ReaderSettings(chineseConversion = conversion, columnLayout = layout)
                val prefs = mutablePreferencesOf()
                ReaderDisplayPreferences.write(prefs, settings)
                assertEquals(settings, ReaderDisplayPreferences.read(prefs, ReaderSettings()))
            }
        }
    }

    @Test
    fun pageTurnSpeedRoundTripsAndFallsBackToStandard() {
        PageTurnSpeed.entries.forEach { speed ->
            val prefs = mutablePreferencesOf()
            ReaderDisplayPreferences.write(prefs, ReaderSettings(pageTurnSpeed = speed))
            assertEquals(speed.name, prefs[stringPreferencesKey("page_turn_speed")])
            assertEquals(speed, ReaderDisplayPreferences.read(prefs, ReaderSettings()).pageTurnSpeed)
        }
        val unknown = mutablePreferencesOf(stringPreferencesKey("page_turn_speed") to "WARP")
        assertEquals(PageTurnSpeed.STANDARD, ReaderDisplayPreferences.read(unknown, ReaderSettings()).pageTurnSpeed)
    }

    @Test
    fun storedNamesAreStable() {
        val prefs = mutablePreferencesOf()
        ReaderDisplayPreferences.write(
            prefs,
            ReaderSettings(
                chineseConversion = ChineseConversion.TRADITIONAL_TO_SIMPLIFIED,
                columnLayout = ColumnLayout.SINGLE,
            ),
        )
        assertEquals("TRADITIONAL_TO_SIMPLIFIED", prefs[stringPreferencesKey("chinese_conversion")])
        assertEquals("SINGLE", prefs[stringPreferencesKey("column_layout")])
    }

    @Test
    fun unknownValuesFallBackToDefaults() {
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("chinese_conversion") to "s2tw",
            stringPreferencesKey("column_layout") to "",
        )
        val read = ReaderDisplayPreferences.read(prefs, ReaderSettings(fontScale = 1.5f))
        assertEquals(ChineseConversion.OFF, read.chineseConversion)
        assertEquals(ColumnLayout.AUTO, read.columnLayout)
        // Other settings pass through untouched.
        assertEquals(1.5f, read.fontScale)
    }
}
