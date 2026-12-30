package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.common.BookMove
import com.zenread.core.common.BookMoveListener
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRuleBook
import com.zenread.core.model.TextRules
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.textRulesDataStore: DataStore<Preferences> by preferencesDataStore(name = "text_rules")

/** The reader's rules for the text of books (docs/text-rules.md). On this device only; not synced. */
@Singleton
class TextRulesRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.textRulesDataStore

    /** Every rule, in the order they apply. */
    val rules: Flow<List<TextRule>> = store.data.map(TextRulePreferences::read).distinctUntilChanged()

    /** Adds [rule] at the end, or replaces the one with its id. Past [TextRules.MAX_RULES] nothing is added. */
    suspend fun save(rule: TextRule) = change { TextRuleList.save(it, rule) }

    suspend fun delete(id: String) = change { rules -> rules.filterNot { it.id == id } }

    /** Puts a deleted rule back before the rule [beforeId], or at the end. */
    suspend fun restore(rule: TextRule, beforeId: String?) = change { TextRuleList.restore(it, rule, beforeId) }

    /** Moves the rule [id] to the place of [toId]: the list on screen may leave out other books' rules. */
    suspend fun move(id: String, toId: String) = change { TextRuleList.move(it, id, toId) }

    /** Rules only for the book of the file [from] are from now on for the file [to]. */
    internal suspend fun moveBook(from: String, to: String) = change { TextRuleList.moveBook(it, from, to) }

    private suspend fun change(transform: (List<TextRule>) -> List<TextRule>) {
        store.edit { prefs -> TextRulePreferences.write(prefs, transform(TextRulePreferences.read(prefs))) }
    }
}

/** The list operations of [TextRulesRepository]. */
internal object TextRuleList {
    fun save(rules: List<TextRule>, rule: TextRule): List<TextRule> = when {
        rules.any { it.id == rule.id } -> rules.map { if (it.id == rule.id) rule else it }
        rules.size >= TextRules.MAX_RULES -> rules
        else -> rules + rule
    }

    fun restore(rules: List<TextRule>, rule: TextRule, beforeId: String?): List<TextRule> {
        if (rules.any { it.id == rule.id } || rules.size >= TextRules.MAX_RULES) return rules
        val at = rules.indexOfFirst { it.id == beforeId }.takeIf { it >= 0 } ?: rules.size
        return rules.take(at) + rule + rules.drop(at)
    }

    fun move(rules: List<TextRule>, id: String, toId: String): List<TextRule> {
        val from = rules.indexOfFirst { it.id == id }
        val to = rules.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0) return rules
        return rules.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun moveBook(rules: List<TextRule>, from: String, to: String): List<TextRule> = rules.map { rule ->
        val book = rule.book
        if (book?.fileHash == from) rule.copy(book = book.copy(fileHash = to)) else rule
    }
}

/** The chapters of a TXT were redone and its file is another one now (docs/txt-chapters.md). */
internal class TextRulesBookMove @Inject constructor(private val rules: TextRulesRepository) : BookMoveListener {
    override suspend fun onBookMoved(move: BookMove) = rules.moveBook(move.oldHash, move.newHash)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class TextRulesBookMoveModule {
    @Binds
    @IntoSet
    abstract fun listener(listener: TextRulesBookMove): BookMoveListener
}

/** One JSON list under one key: the order matters and the rules are always read together. */
internal object TextRulePreferences {
    private val RULES = stringPreferencesKey("rules")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(StoredRule.serializer())

    fun read(prefs: Preferences): List<TextRule> =
        prefs[RULES]?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty().map { it.toRule() }

    fun write(prefs: MutablePreferences, rules: List<TextRule>) {
        if (rules.isEmpty()) prefs.remove(RULES) else prefs[RULES] = json.encodeToString(serializer, rules.map(::StoredRule))
    }

    @Serializable
    private data class StoredRule(
        val id: String,
        val pattern: String,
        val replacement: String = "",
        val regex: Boolean = false,
        val hideParagraph: Boolean = false,
        val name: String = "",
        val enabled: Boolean = true,
        val bookHash: String? = null,
        val bookTitle: String = "",
    ) {
        constructor(rule: TextRule) : this(
            rule.id, rule.pattern, rule.replacement, rule.regex, rule.hideParagraph, rule.name, rule.enabled,
            rule.book?.fileHash, rule.book?.title.orEmpty(),
        )

        fun toRule() = TextRule(
            id, pattern, replacement, regex, hideParagraph, name, enabled, bookHash?.let { TextRuleBook(it, bookTitle) },
        )
    }
}
