package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.ChapterRule
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.chapterRulesDataStore: DataStore<Preferences> by preferencesDataStore(name = "chapter_rules")

/** The reader's own rules for finding the chapters of a TXT (docs/txt-chapters.md §3). On this device only. */
@Singleton
class ChapterRulesRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.chapterRulesDataStore

    /** In the order they were added. */
    val rules: Flow<List<ChapterRule.Custom>> = store.data.map(ChapterRulePreferences::read).distinctUntilChanged()

    /** Adds [rule] at the end, or replaces the one with its id. Past [ChapterRule.MAX_CUSTOM] nothing is added. */
    suspend fun save(rule: ChapterRule.Custom) = change { rules ->
        when {
            rules.any { it.id == rule.id } -> rules.map { if (it.id == rule.id) rule else it }
            rules.size >= ChapterRule.MAX_CUSTOM -> rules
            else -> rules + rule
        }
    }

    suspend fun delete(id: String) = change { rules -> rules.filterNot { it.id == id } }

    private suspend fun change(transform: (List<ChapterRule.Custom>) -> List<ChapterRule.Custom>) {
        store.edit { prefs -> ChapterRulePreferences.write(prefs, transform(ChapterRulePreferences.read(prefs))) }
    }
}

internal object ChapterRulePreferences {
    private val RULES = stringPreferencesKey("rules")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(StoredRule.serializer())

    fun read(prefs: Preferences): List<ChapterRule.Custom> =
        prefs[RULES]?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
            .map { ChapterRule.Custom(it.id, it.name, it.pattern) }

    fun write(prefs: MutablePreferences, rules: List<ChapterRule.Custom>) {
        if (rules.isEmpty()) {
            prefs.remove(RULES)
        } else {
            prefs[RULES] = json.encodeToString(serializer, rules.map { StoredRule(it.id, it.name, it.pattern) })
        }
    }

    @Serializable
    private data class StoredRule(val id: String, val name: String = "", val pattern: String)
}
