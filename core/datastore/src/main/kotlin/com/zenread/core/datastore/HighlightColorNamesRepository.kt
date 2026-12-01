package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.highlightColorNamesDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "highlight_color_names")

/**
 * The reader's own names for highlight colors (e.g. yellow = "Quotes"), keyed by RRGGBB.
 * Stored on this device only; they are not synced.
 */
@Singleton
class HighlightColorNamesRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.highlightColorNamesDataStore

    /** RRGGBB (upper case) → name; colors without a name are absent. */
    val names: Flow<Map<String, String>> = store.data.map(HighlightColorNamePreferences::read).distinctUntilChanged()

    /** Sets or (with a blank name) clears the names of the given colors. */
    suspend fun setNames(names: Map<String, String>) {
        store.edit { prefs -> names.forEach { (hex, name) -> HighlightColorNamePreferences.write(prefs, hex, name) } }
    }
}

/** Keys are `name_<RRGGBB>`; names are trimmed and limited to [MAX_LENGTH] characters. */
internal object HighlightColorNamePreferences {
    const val MAX_LENGTH = 20
    private const val PREFIX = "name_"
    private val HEX = Regex("^[0-9A-F]{6}$")

    fun read(prefs: Preferences): Map<String, String> = prefs.asMap().mapNotNull { (key, value) ->
        val hex = key.name.removePrefix(PREFIX).takeIf { key.name.startsWith(PREFIX) && HEX.matches(it) }
        val name = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (hex != null && name != null) hex to name else null
    }.toMap()

    fun write(prefs: MutablePreferences, hex: String, name: String) {
        val normalized = hex.uppercase().takeIf { HEX.matches(it) } ?: return
        val key = stringPreferencesKey(PREFIX + normalized)
        val cleaned = name.trim().take(MAX_LENGTH).trim()
        if (cleaned.isEmpty()) prefs.remove(key) else prefs[key] = cleaned
    }
}
