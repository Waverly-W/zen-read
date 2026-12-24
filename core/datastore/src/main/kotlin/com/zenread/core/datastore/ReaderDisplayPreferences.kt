package com.zenread.core.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zenread.core.model.ReaderSettings

/**
 * Keys of the reader's display options ([ReaderSettings.chineseConversion],
 * [ReaderSettings.columnLayout], [ReaderSettings.pageTurnSpeed]) in `reader_settings`. Enum names are stored; unknown or
 * missing values fall back to the defaults.
 */
internal object ReaderDisplayPreferences {
    private val CHINESE_CONVERSION = stringPreferencesKey("chinese_conversion")
    private val COLUMN_LAYOUT = stringPreferencesKey("column_layout")
    private val PAGE_TURN_SPEED = stringPreferencesKey("page_turn_speed")

    /** [settings] with the display options read from [prefs]. */
    fun read(prefs: Preferences, settings: ReaderSettings): ReaderSettings {
        val defaults = ReaderSettings()
        return settings.copy(
            chineseConversion = prefs[CHINESE_CONVERSION].toEnum(defaults.chineseConversion),
            columnLayout = prefs[COLUMN_LAYOUT].toEnum(defaults.columnLayout),
            pageTurnSpeed = prefs[PAGE_TURN_SPEED].toEnum(defaults.pageTurnSpeed),
        )
    }

    fun write(prefs: MutablePreferences, settings: ReaderSettings) {
        prefs[CHINESE_CONVERSION] = settings.chineseConversion.name
        prefs[COLUMN_LAYOUT] = settings.columnLayout.name
        prefs[PAGE_TURN_SPEED] = settings.pageTurnSpeed.name
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
        this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
}
