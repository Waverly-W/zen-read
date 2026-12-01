package com.zenread.core.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.ReaderSettings

/**
 * Keys of the reading aids ([ReaderSettings.progressInfo], [ReaderSettings.clock],
 * [ReaderSettings.focusMode]) in `reader_settings` (docs/reading-aids.md). Enum names are
 * stored; unknown or missing values fall back to the defaults, which are all off.
 */
internal object ReaderAidPreferences {
    private val PROGRESS_INFO = stringPreferencesKey("progress_info")
    private val CLOCK = stringPreferencesKey("reader_clock")
    private val FOCUS_MODE = booleanPreferencesKey("focus_mode")

    /** [settings] with the reading aids read from [prefs]. */
    fun read(prefs: Preferences, settings: ReaderSettings): ReaderSettings {
        val defaults = ReaderSettings()
        return settings.copy(
            progressInfo = prefs[PROGRESS_INFO].toEnum(defaults.progressInfo),
            clock = prefs[CLOCK].toEnum(defaults.clock),
            focusMode = prefs[FOCUS_MODE] ?: defaults.focusMode,
        )
    }

    fun write(prefs: MutablePreferences, settings: ReaderSettings) {
        prefs[PROGRESS_INFO] = settings.progressInfo.name
        prefs[CLOCK] = settings.clock.name
        prefs[FOCUS_MODE] = settings.focusMode
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
        this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
}
