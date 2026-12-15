package com.zenread.feature.review

import android.util.Log
import com.zenread.data.tts.BookScript
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineFactory
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsSettingsRepository
import com.zenread.data.tts.TtsText
import com.zenread.data.tts.TtsTextRewriter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Reads one highlight aloud with the engine, voice, speed and pitch chosen in Settings › TTS.
 * It drives a [TtsEngine] directly instead of the book playback session
 * ([TtsPlaybackController]), which needs a foliate-js page as its text source. Engines are
 * tried in the session's order (auto mode, or the chosen engine) and then the system engine, so
 * a failure (offline voice not downloaded, no network, missing key) falls back. Book playback in progress is paused first, so two voices never overlap.
 * Not a media session: no notification, no audio focus handling; it is a few seconds of speech
 * while the review page is open.
 */
class ReviewSpeaker @Inject constructor(
    private val engines: TtsEngineFactory,
    private val ttsSettings: TtsSettingsRepository,
    private val playback: TtsPlaybackController,
) {
    private val _speaking = MutableStateFlow<String?>(null)

    /** Id of the text being read, null when silent. */
    val speaking: StateFlow<String?> = _speaking.asStateFlow()

    private var job: Job? = null

    /** Reads [text] (tagged [id]); stops whatever was being read before. */
    fun speak(scope: CoroutineScope, id: String, text: String) {
        stop()
        if (!TtsText.isSpeakable(text)) return
        _speaking.value = id
        job = scope.launch(Dispatchers.Main.immediate) {
            try {
                if (playback.state.value.playing) playback.pause()
                val settings = ttsSettings.current()
                // Same replacement rules as book read-aloud.
                val rewritten = TtsTextRewriter(ttsSettings.currentSpokenRules()).rewrite(text).text
                val pieces = TtsText.split(TtsText.normalize(rewritten), MAX_PIECE).filter(TtsText::isSpeakable)
                if (pieces.isEmpty()) return@launch
                // An English quote in a Chinese book gets an English voice.
                val script = BookScript.detect(listOf(rewritten))
                // The session's order (auto mode, or the chosen engine), then the system engine.
                val order = (engines.candidates(settings) + TtsEngineType.SYSTEM).distinct()
                var failure: Throwable? = null
                for (type in order) {
                    val spoken = runCatching { speakWith(type, settings, pieces, script) }
                        .onFailure { if (it is CancellationException) throw it }
                    val error = spoken.exceptionOrNull()
                    failure = error
                    if (error == null) break
                    Log.w(TAG, "$type failed: ${error.javaClass.simpleName}")
                }
                failure?.let { throw it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the type: never the highlight's text.
                Log.w(TAG, "Read aloud failed: ${e.javaClass.simpleName}")
            } finally {
                if (_speaking.value == id) _speaking.value = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _speaking.value = null
    }

    /**
     * Stops and releases the engines; call once when the owner goes away (the speaker is not
     * used again). The engines are released after the reading has wound down.
     */
    fun release() {
        val running = job
        stop()
        if (running == null) {
            releaseEngines()
        } else {
            running.invokeOnCompletion { releaseEngines() }
        }
    }

    /** Engines are kept between taps (a system engine binds to a service when created). Main thread only. */
    private val engineCache = HashMap<EngineKey, TtsEngine>()

    /** The system engine's package is part of the key, so switching it in Settings takes effect. */
    private data class EngineKey(val type: TtsEngineType, val systemEngine: String?)

    private fun releaseEngines() {
        val all = engineCache.values.toList()
        engineCache.clear()
        all.forEach { runCatching { it.release() } }
    }

    private suspend fun speakWith(type: TtsEngineType, settings: TtsSettings, pieces: List<String>, script: BookScript?) {
        val key = EngineKey(type, settings.systemEngine.takeIf { type == TtsEngineType.SYSTEM })
        val engine = engineCache.getOrPut(key) { engines.create(settings, type) }
        try {
            val params = settings.speechParams(type, script)
            for ((index, piece) in pieces.withIndex()) {
                if (engine.wantsPrefetch) engine.prefetch(pieces.drop(index).map { TtsSentence(it) }, params)
                engine.speak(TtsSentence(piece), params) {}
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed engine may be unusable (voice not downloaded, init failed): start fresh next time.
            if (engineCache[key] === engine) engineCache.remove(key)
            engine.release()
            throw e
        }
    }

    private companion object {
        const val TAG = "DailyReview"

        /** Online engines get one request per piece; system engines split again by their own limit. */
        const val MAX_PIECE = 300
    }
}
