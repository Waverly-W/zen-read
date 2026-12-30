package com.zenread.feature.ttsvoices

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.tts.BookScript
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineFactory
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsSettingsRepository
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.PackState
import com.zenread.data.tts.roles.RoleVoices
import com.zenread.data.tts.roles.VoiceContext
import com.zenread.data.tts.roles.VoiceStyle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How dialogue sounds with the engine in use. */
data class DialogueVoiceState(
    val enabled: Boolean,
    /** The engine reading now, else the one the settings start with. */
    val engine: TtsEngineType,
    /** The reader's pick; null when it is automatic (or the pick cannot be used). */
    val picked: String?,
    /** What dialogue is read with; null when this engine cannot sound different. */
    val style: VoiceStyle?,
    /** The narrator's voice, to tell a pitch change from another voice. */
    val narrator: String?,
    val choices: List<TtsVoice>,
)

/**
 * Settings of the dialogue voice (docs/multi-voice.md), for the engine in use. Changes apply to
 * a running session at once, like a change of the narrator's voice.
 */
@HiltViewModel
class DialogueVoiceViewModel @Inject constructor(
    private val repository: TtsSettingsRepository,
    private val engines: TtsEngineFactory,
    private val playback: TtsPlaybackController,
    offlineModels: OfflineModelStore,
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<DialogueVoiceState?> = combine(
        repository.settings,
        playback.state.map { it.engine.takeIf { _ -> it.active } }.distinctUntilChanged(),
        offlineModels.states.map { states -> states.filterValues { it == PackState.Installed }.keys }.distinctUntilChanged(),
    ) { settings, playing, _ -> settings to (playing ?: settings.primaryEngine) }
        .mapLatest { (settings, engine) ->
            // Not worth starting a system engine for a switch that is off.
            val voices = if (settings.dialogueVoice) voices(engine, settings) else emptyList()
            // Picks are for Chinese; other languages follow from them (LanguageVoices).
            val context = VoiceContext(engine, settings, BookScript.CHINESE, voices)
            DialogueVoiceState(
                enabled = settings.dialogueVoice,
                engine = engine,
                picked = RoleVoices.picked(context, settings.dialogueVoices[engine]),
                style = RoleVoices.dialogue(context),
                narrator = context.narrator,
                choices = RoleVoices.choices(context),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private data class CatalogKey(val engine: TtsEngineType, val systemEngine: String?)

    private var systemVoices: Pair<CatalogKey, List<TtsVoice>>? = null

    /** The system engine has to be started for its list, so that one is kept. */
    private suspend fun voices(engine: TtsEngineType, settings: TtsSettings): List<TtsVoice> {
        val key = CatalogKey(engine, settings.systemEngine)
        systemVoices?.takeIf { it.first == key }?.let { return it.second }
        val voices = try {
            engines.roleVoices(engine, settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Voice list failed: ${e.javaClass.simpleName}")
            return emptyList()
        }
        if (engine == TtsEngineType.SYSTEM) systemVoices = key to voices
        return voices
    }

    fun setEnabled(enabled: Boolean) = apply { it.copy(dialogueVoice = enabled) }

    /** Picks [voice] for dialogue read by [engine]; null goes back to the automatic choice. */
    fun pick(engine: TtsEngineType, voice: String?) = apply {
        it.copy(dialogueVoices = if (voice == null) it.dialogueVoices - engine else it.dialogueVoices + (engine to voice))
    }

    private fun apply(change: (TtsSettings) -> TtsSettings) {
        viewModelScope.launch {
            repository.update(change)
            playback.reconfigure()
        }
    }

    private val _previewing = MutableStateFlow<String?>(null)

    /** Id of the voice being previewed. */
    val previewing: StateFlow<String?> = _previewing.asStateFlow()

    private var previewJob: Job? = null

    /** Speaks [sample] with [voice] (pausing book playback), or stops when it is already playing. */
    fun preview(engine: TtsEngineType, voice: String, sample: String) {
        val again = _previewing.value == voice
        stopPreview()
        if (again) return
        _previewing.value = voice
        previewJob = viewModelScope.launch {
            if (playback.state.value.playing) playback.pause()
            val settings = repository.current()
            val speaker: TtsEngine = engines.create(settings, engine)
            try {
                speaker.speak(TtsSentence(sample), settings.speechParams(engine).copy(voice = voice)) {}
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Preview failed: ${e.javaClass.simpleName}")
            } finally {
                speaker.release()
                if (_previewing.value == voice) _previewing.value = null
            }
        }
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        _previewing.value = null
    }

    private companion object {
        const val TAG = "ZenVoices"
    }
}
