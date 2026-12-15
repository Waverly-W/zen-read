package com.zenread.feature.ttsvoices

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineFactory
import com.zenread.data.tts.TtsException
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsSettingsRepository
import com.zenread.data.tts.TtsVoicePreset
import com.zenread.data.tts.TtsVoicePresets
import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.PackState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Picks a voice from [TtsVoicePresets]: writes the settings and applies them to a running
 * read-aloud session at once. An offline voice that is not downloaded yet is downloaded first
 * and chosen when it is ready.
 */
@HiltViewModel
class VoiceChoiceViewModel @Inject constructor(
    private val repository: TtsSettingsRepository,
    private val offlineModels: OfflineModelStore,
    private val engines: TtsEngineFactory,
    private val playback: TtsPlaybackController,
) : ViewModel() {
    val settings: StateFlow<TtsSettings?> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val packs: StateFlow<Map<String, PackState>> = offlineModels.states

    private val _pending = MutableStateFlow<String?>(null)

    /** Key of an offline voice chosen while its pack downloads. */
    val pending: StateFlow<String?> = _pending.asStateFlow()

    private val _previewing = MutableStateFlow<String?>(null)

    /** Key of the voice being previewed. */
    val previewing: StateFlow<String?> = _previewing.asStateFlow()

    private var previewJob: Job? = null
    private var previewEngine: TtsEngine? = null

    init {
        viewModelScope.launch {
            offlineModels.states.collect { states ->
                val preset = _pending.value?.let { key -> TtsVoicePresets.all.firstOrNull { it.key == key } } ?: return@collect
                when (states[preset.pack?.id]) {
                    PackState.Installed -> {
                        _pending.value = null
                        select(preset)
                    }
                    is PackState.Failed, PackState.NotInstalled -> _pending.value = null
                    else -> Unit
                }
            }
        }
    }

    fun isAvailable(preset: TtsVoicePreset): Boolean =
        preset.pack?.let { packs.value[it.id] == PackState.Installed } ?: true

    /** Chooses [preset], downloading its pack first when needed. */
    fun choose(preset: TtsVoicePreset) {
        val pack = preset.pack
        if (pack != null && packs.value[pack.id] != PackState.Installed) {
            _pending.value = preset.key
            if (packs.value[pack.id] !is PackState.Downloading) offlineModels.download(pack)
            return
        }
        _pending.value = null
        viewModelScope.launch { select(preset) }
    }

    fun cancelDownload(preset: TtsVoicePreset) {
        preset.pack?.let(offlineModels::cancel)
        if (_pending.value == preset.key) _pending.value = null
    }

    private suspend fun select(preset: TtsVoicePreset) {
        repository.update { TtsVoicePresets.apply(it, preset) }
        playback.reconfigure()
    }

    /** Speaks [sample] with [preset] (pausing book playback), or stops when it is already playing. */
    fun preview(preset: TtsVoicePreset, sample: String) {
        val again = _previewing.value == preset.key
        stopPreview()
        if (again || !isAvailable(preset)) return
        _previewing.value = preset.key
        previewJob = viewModelScope.launch {
            if (playback.state.value.playing) playback.pause()
            val config = repository.current()
            val engine = engines.create(config, preset.engine).also { previewEngine = it }
            try {
                val voice = preset.voice ?: config.voiceFor(preset.engine)
                engine.speak(TtsSentence(sample), SpeechParams(voice, config.rate, config.pitch)) {}
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Preview of ${preset.key} failed: ${(e as? TtsException)?.reason ?: e.javaClass.simpleName}")
            } finally {
                engine.release()
                if (previewEngine === engine) previewEngine = null
                if (_previewing.value == preset.key) _previewing.value = null
            }
        }
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        _previewing.value = null
    }

    override fun onCleared() {
        previewEngine?.release()
    }

    private companion object {
        const val TAG = "ZenVoices"
    }
}
