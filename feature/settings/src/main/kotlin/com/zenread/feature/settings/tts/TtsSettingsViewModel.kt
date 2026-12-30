package com.zenread.feature.settings.tts

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SystemTtsEngineInfo
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineFactory
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsException
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsReplaceRule
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsSettingsRepository
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.OfflineVoicePack
import com.zenread.data.tts.offline.PackState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceListState(
    val engine: TtsEngineType? = null,
    /** System engine package the list belongs to (only for [TtsEngineType.SYSTEM]). */
    val systemEngine: String? = null,
    val loading: Boolean = false,
    val voices: List<TtsVoice> = emptyList(),
    val failed: Boolean = false,
)

enum class PreviewState { IDLE, PLAYING, FAILED }

/** Installed TTS engines, and which one the system settings use by default. */
data class SystemEnginesState(
    val engines: List<SystemTtsEngineInfo> = emptyList(),
    val defaultPackage: String? = null,
    val loaded: Boolean = false,
)

@HiltViewModel
class TtsSettingsViewModel @Inject constructor(
    private val repository: TtsSettingsRepository,
    private val engines: TtsEngineFactory,
    private val offlineModels: OfflineModelStore,
    private val playback: TtsPlaybackController,
) : ViewModel() {
    val settings: StateFlow<TtsSettings?> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Text replacement rules, in the order they apply. */
    val replaceRules: StateFlow<List<TtsReplaceRule>> = repository.replaceRules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Explicit choices for the built-in rules (id → enabled); missing ones use their default. */
    val builtInRuleStates: StateFlow<Map<String, Boolean>> = repository.builtInRuleStates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun setBuiltInRule(id: String, enabled: Boolean) {
        viewModelScope.launch { repository.setBuiltInRule(id, enabled) }
    }

    private val _voices = MutableStateFlow(VoiceListState())
    val voices: StateFlow<VoiceListState> = _voices.asStateFlow()

    private val _hasKey = MutableStateFlow(false)
    val hasKey: StateFlow<Boolean> = _hasKey.asStateFlow()

    private val _preview = MutableStateFlow(PreviewState.IDLE)
    val preview: StateFlow<PreviewState> = _preview.asStateFlow()

    private val _systemEngines = MutableStateFlow(SystemEnginesState())
    val systemEngines: StateFlow<SystemEnginesState> = _systemEngines.asStateFlow()

    private data class VoiceKey(val engine: TtsEngineType, val systemEngine: String?)

    private val voiceCache = mutableMapOf<VoiceKey, List<TtsVoice>>()
    private var voiceJob: Job? = null
    private var previewJob: Job? = null
    private var previewEngine: TtsEngine? = null

    /** Download state of each offline voice pack, by pack id. */
    val offlinePacks: StateFlow<Map<String, PackState>> = offlineModels.states

    init {
        viewModelScope.launch { _hasKey.value = repository.hasOpenAiKey() }
        loadSystemEngines()
        // The offline voice list is whatever is installed; refresh it when that changes.
        viewModelScope.launch {
            offlineModels.states
                .map { states -> states.filterValues { it == PackState.Installed }.keys }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    voiceCache.remove(VoiceKey(TtsEngineType.OFFLINE, null))
                    if (_voices.value.engine == TtsEngineType.OFFLINE) loadVoices(TtsEngineType.OFFLINE, null, force = true)
                }
        }
    }

    fun downloadPack(pack: OfflineVoicePack) = offlineModels.download(pack)

    fun cancelPack(pack: OfflineVoicePack) = offlineModels.cancel(pack)

    fun importPack(pack: OfflineVoicePack, uri: Uri) = offlineModels.import(pack, uri)

    fun deletePack(pack: OfflineVoicePack) {
        viewModelScope.launch {
            stopPreview()
            offlineModels.delete(pack)
            // A voice from the deleted pack falls back to another pack's default.
            repository.update { settings ->
                val voice = settings.offlineVoice
                if (voice != null && voice.startsWith(pack.id + "/")) settings.copy(offlineVoice = null) else settings
            }
        }
    }

    fun update(transform: (TtsSettings) -> TtsSettings) {
        viewModelScope.launch { repository.update(transform) }
    }

    /** Like [update], for engine and voice changes: a running session switches at once. */
    fun updateVoice(transform: (TtsSettings) -> TtsSettings) {
        viewModelScope.launch {
            repository.update(transform)
            playback.reconfigure()
        }
    }

    /** Re-reads the installed engines; an engine may have been installed since the page opened. */
    fun loadSystemEngines() {
        viewModelScope.launch {
            val installed = try {
                engines.systemEngines()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Engine list failed: ${e.javaClass.simpleName}")
                emptyList()
            }
            _systemEngines.value = SystemEnginesState(installed, engines.systemDefaultEngine(), loaded = true)
        }
    }

    /** Switches the system engine; voice names belong to an engine, so the voice resets. */
    fun selectSystemEngine(packageName: String?) = updateVoice { settings ->
        if (settings.systemEngine == packageName) {
            settings
        } else {
            settings.copy(systemEngine = packageName, systemVoice = null, dialogueVoices = settings.dialogueVoices - TtsEngineType.SYSTEM)
        }
    }

    /** [systemEngine] is the system engine package, ignored for other engines. */
    fun loadVoices(engine: TtsEngineType, systemEngine: String?, force: Boolean = false) {
        val key = VoiceKey(engine, systemEngine.takeIf { engine == TtsEngineType.SYSTEM })
        if (!force) {
            voiceCache[key]?.let { cached ->
                _voices.value = VoiceListState(key.engine, key.systemEngine, voices = cached)
                return
            }
            val shown = _voices.value
            if (shown.engine == key.engine && shown.systemEngine == key.systemEngine && shown.loading) return
        }
        voiceJob?.cancel()
        _voices.value = VoiceListState(key.engine, key.systemEngine, loading = true)
        voiceJob = viewModelScope.launch {
            val result = try {
                // Ids key the picker's list; never let a duplicate crash it.
                engines.voices(key.engine, key.systemEngine).distinctBy { it.id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Voice list failed: ${e.javaClass.simpleName}")
                null
            }
            if (result != null) voiceCache[key] = result
            _voices.value = VoiceListState(key.engine, key.systemEngine, voices = result.orEmpty(), failed = result == null)
        }
    }

    /** Adds [rule], or replaces the rule with the same id. */
    fun saveRule(rule: TtsReplaceRule) {
        viewModelScope.launch {
            repository.updateReplaceRules { rules ->
                if (rules.any { it.id == rule.id }) rules.map { if (it.id == rule.id) rule else it } else rules + rule
            }
        }
    }

    fun deleteRule(id: String) {
        viewModelScope.launch { repository.updateReplaceRules { rules -> rules.filterNot { it.id == id } } }
    }

    /** Puts a deleted [rule] back at [index]. */
    fun restoreRule(rule: TtsReplaceRule, index: Int) {
        viewModelScope.launch {
            repository.updateReplaceRules { rules ->
                if (rules.any { it.id == rule.id }) rules else rules.toMutableList().apply { add(index.coerceIn(0, size), rule) }
            }
        }
    }

    /** Moves a rule one place up ([delta] -1) or down (+1); order decides which rule runs first. */
    fun moveRule(id: String, delta: Int) {
        viewModelScope.launch {
            repository.updateReplaceRules { rules ->
                val from = rules.indexOfFirst { it.id == id }
                val to = from + delta
                if (from < 0 || to !in rules.indices) rules else rules.toMutableList().apply { add(to, removeAt(from)) }
            }
        }
    }

    fun saveKey(key: String) {
        viewModelScope.launch {
            repository.setOpenAiKey(key)
            _hasKey.value = repository.hasOpenAiKey()
        }
    }

    fun clearKey() = saveKey("")

    /** Speaks [sample] with the current engine, voice, speed and pitch. */
    fun preview(sample: String) {
        stopPreview()
        previewJob = viewModelScope.launch {
            val config = repository.current()
            _preview.value = PreviewState.PLAYING
            // Same order as a reading session: in auto mode a failing engine hands over.
            for (type in engines.candidates(config)) {
                val engine = engines.create(config, type).also { previewEngine = it }
                try {
                    engine.speak(TtsSentence(sample), SpeechParams(config.voiceFor(type), config.rate, config.pitch)) {}
                    _preview.value = PreviewState.IDLE
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Preview with $type failed: ${(e as? TtsException)?.reason ?: e.javaClass.simpleName}")
                } finally {
                    engine.release()
                    if (previewEngine === engine) previewEngine = null
                }
            }
            _preview.value = PreviewState.FAILED
        }
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        _preview.update { if (it == PreviewState.PLAYING) PreviewState.IDLE else it }
    }

    override fun onCleared() {
        previewEngine?.release()
    }

    private companion object {
        const val TAG = "ZenTtsSettings"
    }
}
