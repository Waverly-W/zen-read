package com.zenread.data.tts

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.datastore.SecretStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.ttsDataStore: DataStore<Preferences> by preferencesDataStore(name = "tts_settings")

/** Read-aloud preferences (own DataStore file); the OpenAI key lives in [SecretStore]. */
@Singleton
class TtsSettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
) {
    private val store = context.ttsDataStore

    val settings: Flow<TtsSettings> = store.data.map { it.toSettings() }

    suspend fun current(): TtsSettings = settings.first()

    /** Text replacement rules, in the order they are applied. */
    val replaceRules: Flow<List<TtsReplaceRule>> = store.data.map { decodeRules(it[REPLACE_RULES]) }.distinctUntilChanged()

    /** The user's explicit choices for [BuiltInTtsRules], id → enabled; others use their default. */
    val builtInRuleStates: Flow<Map<String, Boolean>> =
        store.data.map { decodeStates(it[BUILT_IN_RULES]) }.distinctUntilChanged()

    suspend fun setBuiltInRule(id: String, enabled: Boolean) {
        store.edit { prefs ->
            val next = decodeStates(prefs[BUILT_IN_RULES]) + (id to enabled)
            prefs[BUILT_IN_RULES] = json.encodeToString(statesSerializer, next)
        }
    }

    /** Everything applied before speaking: enabled built-in rules, then the user's rules. */
    val spokenRules: Flow<List<TtsReplaceRule>> = store.data.map { prefs ->
        BuiltInTtsRules.enabled(decodeStates(prefs[BUILT_IN_RULES])) + decodeRules(prefs[REPLACE_RULES])
    }.distinctUntilChanged()

    suspend fun currentSpokenRules(): List<TtsReplaceRule> = spokenRules.first()

    private fun decodeStates(raw: String?): Map<String, Boolean> =
        raw?.let { runCatching { json.decodeFromString(statesSerializer, it) }.getOrNull() }.orEmpty()

    suspend fun updateReplaceRules(transform: (List<TtsReplaceRule>) -> List<TtsReplaceRule>) {
        store.edit { prefs ->
            val next = transform(decodeRules(prefs[REPLACE_RULES]))
            if (next.isEmpty()) prefs.remove(REPLACE_RULES) else prefs[REPLACE_RULES] = json.encodeToString(rulesSerializer, next)
        }
    }

    private fun decodeRules(raw: String?): List<TtsReplaceRule> =
        raw?.let { runCatching { json.decodeFromString(rulesSerializer, it) }.getOrNull() }.orEmpty()

    suspend fun update(transform: (TtsSettings) -> TtsSettings) {
        store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[AUTO_ENGINE] = next.autoEngine
            prefs[ENGINE] = next.engine.name
            if (next.systemEngine == null) prefs.remove(SYSTEM_ENGINE) else prefs[SYSTEM_ENGINE] = next.systemEngine
            if (next.systemVoice == null) prefs.remove(SYSTEM_VOICE) else prefs[SYSTEM_VOICE] = next.systemVoice
            if (next.offlineVoice == null) prefs.remove(OFFLINE_VOICE) else prefs[OFFLINE_VOICE] = next.offlineVoice
            prefs[EDGE_VOICE] = next.edgeVoice
            prefs[OPENAI_BASE_URL] = next.openAiBaseUrl
            prefs[OPENAI_MODEL] = next.openAiModel
            prefs[OPENAI_VOICE] = next.openAiVoice
            prefs[RATE] = next.rate.coerceIn(TtsSettings.RATE_RANGE)
            prefs[PITCH] = next.pitch.coerceIn(TtsSettings.PITCH_RANGE)
            prefs[SLEEP_MINUTES] = next.sleepTimerMinutes
            prefs[MATCH_LANGUAGE] = next.matchBookLanguage
            prefs[DIALOGUE_VOICE] = next.dialogueVoice
            prefs[CAST_VOICES] = next.castVoices
            DIALOGUE_VOICES.forEach { (engine, key) ->
                next.dialogueVoices[engine]?.let { prefs[key] = it } ?: prefs.remove(key)
            }
        }
    }

    suspend fun offlineOfferStatus(): OfflineOfferStatus =
        store.data.first()[OFFLINE_OFFER]?.let { raw -> OfflineOfferStatus.entries.firstOrNull { it.name == raw } }
            ?: OfflineOfferStatus.NONE

    suspend fun setOfflineOfferStatus(status: OfflineOfferStatus) {
        store.edit { it[OFFLINE_OFFER] = status.name }
    }

    suspend fun openAiKey(): String? = secrets.get(OPENAI_KEY)

    suspend fun hasOpenAiKey(): Boolean = secrets.contains(OPENAI_KEY)

    /** Null or blank removes the key. */
    suspend fun setOpenAiKey(key: String?) = secrets.set(OPENAI_KEY, key?.trim())

    private fun Preferences.toSettings(): TtsSettings {
        val defaults = TtsSettings()
        return TtsSettings(
            // Installs that never saved TTS settings get auto; anyone who did keeps their engine.
            autoEngine = this[AUTO_ENGINE] ?: (this[ENGINE] == null),
            engine = this[ENGINE]?.let { name -> TtsEngineType.entries.firstOrNull { it.name == name } } ?: defaults.engine,
            systemEngine = this[SYSTEM_ENGINE],
            systemVoice = this[SYSTEM_VOICE],
            offlineVoice = this[OFFLINE_VOICE],
            edgeVoice = this[EDGE_VOICE] ?: defaults.edgeVoice,
            openAiBaseUrl = this[OPENAI_BASE_URL] ?: defaults.openAiBaseUrl,
            openAiModel = this[OPENAI_MODEL] ?: defaults.openAiModel,
            openAiVoice = this[OPENAI_VOICE] ?: defaults.openAiVoice,
            rate = this[RATE] ?: defaults.rate,
            pitch = this[PITCH] ?: defaults.pitch,
            sleepTimerMinutes = this[SLEEP_MINUTES] ?: defaults.sleepTimerMinutes,
            matchBookLanguage = this[MATCH_LANGUAGE] ?: defaults.matchBookLanguage,
            dialogueVoice = this[DIALOGUE_VOICE] ?: defaults.dialogueVoice,
            castVoices = this[CAST_VOICES] ?: defaults.castVoices,
            dialogueVoices = DIALOGUE_VOICES.mapNotNull { (engine, key) -> this[key]?.let { engine to it } }.toMap(),
        )
    }

    private companion object {
        const val OPENAI_KEY = "tts.openai.apiKey"
        val AUTO_ENGINE = booleanPreferencesKey("auto_engine")
        val ENGINE = stringPreferencesKey("engine")
        val SYSTEM_ENGINE = stringPreferencesKey("system_engine")
        val SYSTEM_VOICE = stringPreferencesKey("system_voice")
        val OFFLINE_VOICE = stringPreferencesKey("offline_voice")
        val EDGE_VOICE = stringPreferencesKey("edge_voice")
        val OPENAI_BASE_URL = stringPreferencesKey("openai_base_url")
        val OPENAI_MODEL = stringPreferencesKey("openai_model")
        val OPENAI_VOICE = stringPreferencesKey("openai_voice")
        val RATE = floatPreferencesKey("rate")
        val PITCH = floatPreferencesKey("pitch")
        val SLEEP_MINUTES = intPreferencesKey("sleep_minutes")
        val MATCH_LANGUAGE = booleanPreferencesKey("match_book_language")
        val DIALOGUE_VOICE = booleanPreferencesKey("dialogue_voice")
        val CAST_VOICES = booleanPreferencesKey("cast_voices")
        val DIALOGUE_VOICES = TtsEngineType.entries.associateWith { stringPreferencesKey("dialogue_voice_${it.name.lowercase()}") }
        val OFFLINE_OFFER = stringPreferencesKey("offline_offer")
        val REPLACE_RULES = stringPreferencesKey("replace_rules")
        val BUILT_IN_RULES = stringPreferencesKey("builtin_rules")
        val statesSerializer = MapSerializer(String.serializer(), Boolean.serializer())
        val json = Json { ignoreUnknownKeys = true }
        val rulesSerializer = ListSerializer(TtsReplaceRule.serializer())
    }
}
