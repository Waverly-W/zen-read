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
import com.zenread.data.tts.roles.CastBook
import com.zenread.data.tts.roles.CastMember
import com.zenread.data.tts.roles.CastStore
import com.zenread.data.tts.roles.DialogueAttributor
import com.zenread.data.tts.roles.ParagraphFlow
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
    /** Each character has a voice of their own, worked out with the reader's AI provider. */
    val castEnabled: Boolean = false,
    /** Whether an AI provider is set up. */
    val castAvailable: Boolean = false,
)

/** The characters met so far in the book being read aloud. */
data class CastListState(
    val bookId: Long,
    val engine: TtsEngineType,
    val members: List<CastRow>,
    /** Voices to pick from, in the book's language. */
    val choices: List<TtsVoice>,
    /** Working out who speaks failed the last time. */
    val failed: Boolean,
)

/** [picked] is the reader's choice, [style] what the character sounds like (null: like all dialogue). */
data class CastRow(val member: CastMember, val picked: String?, val style: VoiceStyle?)

/**
 * Settings of the dialogue voice (docs/multi-voice.md), for the engine in use. Changes apply to
 * a running session at once, like a change of the narrator's voice.
 */
@HiltViewModel
class DialogueVoiceViewModel @Inject constructor(
    private val repository: TtsSettingsRepository,
    private val engines: TtsEngineFactory,
    private val playback: TtsPlaybackController,
    private val castStore: CastStore,
    attributor: DialogueAttributor,
    offlineModels: OfflineModelStore,
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<DialogueVoiceState?> = combine(
        repository.settings,
        playback.state.map { it.engine.takeIf { _ -> it.active } }.distinctUntilChanged(),
        offlineModels.states.map { states -> states.filterValues { it == PackState.Installed }.keys }.distinctUntilChanged(),
        attributor.available,
    ) { settings, playing, _, ai -> Triple(settings, playing ?: settings.primaryEngine, ai) }
        .mapLatest { (settings, engine, ai) ->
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
                castEnabled = settings.castVoices,
                castAvailable = ai,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Null unless a book is being read with a voice for each character. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val cast: StateFlow<CastListState?> = playback.castState
        .flatMapLatest { session ->
            if (session == null) return@flatMapLatest flowOf(null)
            combine(
                repository.settings,
                playback.state.map { it.engine to ParagraphFlow.section(it.sentence?.cfi) }.distinctUntilChanged(),
                castStore.members(session.bookId),
                castStore.voices(session.bookId),
            ) { settings, (engine, section), members, voices ->
                val context = VoiceContext(engine, settings, session.script, voices(engine, settings))
                CastListState(
                    bookId = session.bookId,
                    engine = engine,
                    members = CastBook.shown(members, section).map { member ->
                        val picked = voices.firstOrNull { it.name == member.name && it.engine == engine }?.voice
                        CastRow(member, picked, RoleVoices.character(context, member, picked))
                    },
                    choices = RoleVoices.choices(context),
                    failed = session.failed,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setCastEnabled(enabled: Boolean) = apply { it.copy(castVoices = enabled) }

    /** Gives a character [voice] for the engine in use; null goes back to the automatic one. */
    fun pickForCharacter(cast: CastListState, name: String, voice: String?) {
        viewModelScope.launch {
            castStore.setVoice(cast.bookId, name, cast.engine, voice)
            playback.reconfigure()
        }
    }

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
