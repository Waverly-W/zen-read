package com.zenread.core.datastore

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.ComicBackground
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme
import com.zenread.core.model.ComicWebtoonGap
import com.zenread.core.model.ComicWidePage
import com.zenread.core.model.ComicZoomStart
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicPreferencesTest {
    @Test
    fun emptyStoreGivesDefaults() {
        assertEquals(ComicSettings(), ComicPreferences.read(emptyPreferences()))
    }

    @Test
    fun everyEnumValueRoundTrips() {
        val variants = ComicReadingMode.entries.map { ComicSettings(readingMode = it) } +
            ComicScaleType.entries.map { ComicSettings(scaleType = it) } +
            ComicZoomStart.entries.map { ComicSettings(zoomStart = it) } +
            ComicDoublePage.entries.map { ComicSettings(doublePage = it) } +
            ComicWidePage.entries.map { ComicSettings(widePage = it) } +
            ComicWebtoonGap.entries.map { ComicSettings(webtoonGap = it) } +
            ComicTapScheme.entries.map { ComicSettings(tapScheme = it) } +
            ComicTapInvert.entries.map { ComicSettings(tapInvert = it) } +
            ComicBackground.entries.map { ComicSettings(background = it) }
        variants.forEach { settings ->
            val prefs = mutablePreferencesOf()
            ComicPreferences.write(prefs, settings)
            assertEquals(settings, ComicPreferences.read(prefs))
        }
    }

    @Test
    fun everyFlagRoundTrips() {
        val flipped = ComicSettings(
            autoDetectMode = false,
            cropBorders = true,
            tapHintSeen = true,
            useLegacyReader = true,
        )
        val prefs = mutablePreferencesOf()
        ComicPreferences.write(prefs, flipped)
        assertEquals(flipped, ComicPreferences.read(prefs))
    }

    @Test
    fun storedNamesAreStable() {
        val prefs = mutablePreferencesOf()
        ComicPreferences.write(
            prefs,
            ComicSettings(
                readingMode = ComicReadingMode.WEBTOON,
                scaleType = ComicScaleType.FIT_WIDTH,
                tapScheme = ComicTapScheme.KINDLE,
                background = ComicBackground.GRAY,
                doublePage = ComicDoublePage.OFF,
                autoDetectMode = false,
            ),
        )
        assertEquals("WEBTOON", prefs[stringPreferencesKey("reading_mode")])
        assertEquals("FIT_WIDTH", prefs[stringPreferencesKey("scale_type")])
        assertEquals("KINDLE", prefs[stringPreferencesKey("tap_scheme")])
        assertEquals("GRAY", prefs[stringPreferencesKey("background")])
        assertEquals("OFF", prefs[stringPreferencesKey("double_page_mode")])
        assertEquals(false, prefs[booleanPreferencesKey("auto_detect_mode")])
    }

    @Test
    fun unknownValuesFallBackToDefaults() {
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("reading_mode") to "PANELS",
            stringPreferencesKey("scale_type") to "",
            stringPreferencesKey("double_page_mode") to "on",
            stringPreferencesKey("tap_scheme") to "GRID_3X3",
            stringPreferencesKey("background") to "SEPIA",
        )
        assertEquals(ComicSettings(), ComicPreferences.read(prefs))
    }

    @Test
    fun oldDoublePageKeyIsIgnoredAndDropped() {
        val prefs = mutablePreferencesOf(stringPreferencesKey("double_page") to "OFF")
        assertEquals(ComicDoublePage.AUTO, ComicPreferences.read(prefs).doublePage)
        ComicPreferences.write(prefs, ComicSettings())
        assertEquals(null, prefs[stringPreferencesKey("double_page")])
    }
}
