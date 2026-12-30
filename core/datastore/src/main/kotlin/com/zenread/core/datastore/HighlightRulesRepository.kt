package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.HighlightPreset
import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleScope
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val Context.highlightRulesDataStore: DataStore<Preferences> by preferencesDataStore(name = "highlight_rules")

/** The in-text highlight rules (docs/highlight-rules.md). Stored on this device only; not synced. */
@Singleton
class HighlightRulesRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.highlightRulesDataStore

    val settings: Flow<HighlightRuleSettings> = store.data.map(HighlightRulePreferences::read).distinctUntilChanged()

    suspend fun update(transform: (HighlightRuleSettings) -> HighlightRuleSettings) {
        store.edit { HighlightRulePreferences.write(it, transform(HighlightRulePreferences.read(it))) }
    }
}

/**
 * Presets are `<name>_enabled` and `<name>_style` (`MARK/TONE`); the user's rules are one JSON
 * list. Unknown enum names fall back to the defaults.
 */
internal object HighlightRulePreferences {
    private const val DIALOGUE = "dialogue"
    private const val NAMES = "names"
    private const val AUTHOR_NOTES = "author_notes"
    private val USER_RULES = stringPreferencesKey("user_rules")
    private val JSON = Json { ignoreUnknownKeys = true }

    fun read(prefs: Preferences): HighlightRuleSettings {
        val defaults = HighlightRuleSettings()
        return HighlightRuleSettings(
            dialogue = prefs.preset(DIALOGUE, defaults.dialogue),
            names = prefs.preset(NAMES, defaults.names),
            authorNotes = prefs.preset(AUTHOR_NOTES, defaults.authorNotes),
            rules = prefs[USER_RULES]?.let { json ->
                runCatching { JSON.decodeFromString<List<StoredRule>>(json) }.getOrNull()
            }.orEmpty().map { it.toModel() }.distinctBy { it.id }.take(HighlightRuleSettings.MAX_RULES),
        )
    }

    fun write(prefs: MutablePreferences, settings: HighlightRuleSettings) {
        prefs.putPreset(DIALOGUE, settings.dialogue)
        prefs.putPreset(NAMES, settings.names)
        prefs.putPreset(AUTHOR_NOTES, settings.authorNotes)
        prefs[USER_RULES] = JSON.encodeToString(settings.rules.map(::StoredRule))
    }

    private fun Preferences.preset(name: String, default: HighlightPreset) = HighlightPreset(
        enabled = this[booleanPreferencesKey("${name}_enabled")] ?: default.enabled,
        style = parseStyle(this[stringPreferencesKey("${name}_style")], default.style),
    )

    private fun MutablePreferences.putPreset(name: String, preset: HighlightPreset) {
        this[booleanPreferencesKey("${name}_enabled")] = preset.enabled
        this[stringPreferencesKey("${name}_style")] = preset.style.stored()
    }

    private fun HighlightRuleStyle.stored() = "${mark.name}/${tone.name}"

    private fun parseStyle(value: String?, default: HighlightRuleStyle): HighlightRuleStyle {
        val parts = value.orEmpty().split('/')
        return HighlightRuleStyle(
            mark = parts.getOrNull(0).toEnum(default.mark),
            tone = parts.getOrNull(1).toEnum(default.tone),
        )
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
        this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    @Serializable
    private data class StoredRule(
        val id: String,
        val name: String = "",
        val pattern: String,
        val regex: Boolean = false,
        val style: String = "",
        val scope: String = "",
        val enabled: Boolean = true,
    ) {
        constructor(rule: HighlightRule) : this(
            id = rule.id,
            name = rule.name,
            pattern = rule.pattern,
            regex = rule.regex,
            style = rule.style.stored(),
            scope = rule.scope.name,
            enabled = rule.enabled,
        )

        fun toModel() = HighlightRule(
            id = id,
            name = name,
            pattern = pattern,
            regex = regex,
            style = parseStyle(style, HighlightRuleStyle(HighlightRuleMark.BACKGROUND, HighlightRuleTone.ORANGE)),
            scope = scope.toEnum(HighlightRuleScope.ALL),
            enabled = enabled,
        )
    }
}
