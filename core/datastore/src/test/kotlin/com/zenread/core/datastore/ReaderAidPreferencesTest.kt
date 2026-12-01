package com.zenread.core.datastore

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.ProgressInfo
import com.zenread.core.model.ReaderClock
import com.zenread.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReaderAidPreferencesTest {
    @Test
    fun emptyStoreKeepsEverythingOff() {
        val read = ReaderAidPreferences.read(emptyPreferences(), ReaderSettings())
        assertEquals(ProgressInfo.OFF, read.progressInfo)
        assertEquals(ReaderClock.OFF, read.clock)
        assertFalse(read.focusMode)
    }

    @Test
    fun everyValueRoundTrips() {
        ProgressInfo.entries.forEach { info ->
            ReaderClock.entries.forEach { clock ->
                listOf(true, false).forEach { focus ->
                    val settings = ReaderSettings(progressInfo = info, clock = clock, focusMode = focus)
                    val prefs = mutablePreferencesOf()
                    ReaderAidPreferences.write(prefs, settings)
                    assertEquals(settings, ReaderAidPreferences.read(prefs, ReaderSettings()))
                }
            }
        }
    }

    @Test
    fun storedNamesAreStable() {
        val prefs = mutablePreferencesOf()
        ReaderAidPreferences.write(
            prefs,
            ReaderSettings(progressInfo = ProgressInfo.TIME_LEFT, clock = ReaderClock.TIME_AND_BATTERY, focusMode = true),
        )
        assertEquals("TIME_LEFT", prefs[stringPreferencesKey("progress_info")])
        assertEquals("TIME_AND_BATTERY", prefs[stringPreferencesKey("reader_clock")])
        assertEquals(true, prefs[booleanPreferencesKey("focus_mode")])
    }

    @Test
    fun unknownValuesFallBackToDefaults() {
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("progress_info") to "WORDS_LEFT",
            stringPreferencesKey("reader_clock") to "",
        )
        val read = ReaderAidPreferences.read(prefs, ReaderSettings(fontScale = 1.5f))
        assertEquals(ProgressInfo.OFF, read.progressInfo)
        assertEquals(ReaderClock.OFF, read.clock)
        assertEquals(1.5f, read.fontScale)
    }
}
