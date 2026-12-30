package com.zenread.data.tts.offline

import android.util.Log
import com.zenread.data.tts.PrefetchWindow
import com.zenread.data.tts.SpeechItem
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SpeechProgress
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsException
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsText
import com.zenread.data.tts.TtsVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Reads with an on-device model: one worker synthesizes the current and upcoming sentences in
 * reading order, chunk by chunk, and [PcmPlayer] plays each chunk as soon as it exists. Unlike
 * the clip engine used for online voices, the first words play after the first clause has been
 * synthesized rather than the whole sentence, and sentences join without a player restart.
 */
internal class OfflineTtsEngine(
    private val synthesizer: OfflineSynthesizer,
    private val player: PcmPlayer,
    private val prefetchCount: Int = DEFAULT_PREFETCH,
) : TtsEngine {
    override val type = TtsEngineType.OFFLINE
    override val wantsPrefetch = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private data class Key(val text: String, val params: SpeechParams)

    /** One sentence's audio, filled by the worker while the player drains it. */
    private class Speech(val key: Key) {
        val audio = Channel<PcmChunk>(Channel.UNLIMITED)

        /** The synthesis, once the worker got to this sentence. Main thread only. */
        var job: Job? = null

        /** Frames produced so far; final once [done]. Written on the synthesis thread. */
        @Volatile var frames = 0L
        @Volatile var done = false

        /** No longer wanted: stops its synthesis at the next chunk and drops its audio. */
        fun abandon() {
            job?.cancel()
            audio.cancel()
        }
    }

    /** Wanted sentences in reading order, the current one first. Main thread only. */
    private val speeches = LinkedHashMap<Key, Speech>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null

    override fun prefetch(upcoming: List<TtsSentence>, params: SpeechParams) {
        val keys = upcoming.asSequence()
            .filter { TtsText.isSpeakable(it.text) }
            .take(prefetchCount)
            .map { Key(TtsText.normalize(it.text), params) }
            .toList()
        want(keys)
    }

    override fun prefetchItems(upcoming: List<SpeechItem>) = want(
        PrefetchWindow.ahead(upcoming, prefetchCount, PREFETCH_CHARS).map { Key(TtsText.normalize(it.text), it.params) },
    )

    private fun want(keys: List<Key>) {
        PrefetchWindow.retain(speeches, keys).forEach(Speech::abandon)
        // Re-insert in reading order: going back a sentence puts it ahead of the ones after it.
        val kept = keys.associateWith { speeches.remove(it) ?: Speech(it) }
        speeches.putAll(kept)
        startWorker()
    }

    private fun speechFor(key: Key): Speech {
        speeches[key]?.let { return it }
        // Not prefetched (a voice preview, say): make it the next one to synthesize.
        val speech = Speech(key)
        val rest = speeches.toMap()
        speeches.clear()
        speeches[key] = speech
        speeches.putAll(rest)
        startWorker()
        return speech
    }

    private fun startWorker() {
        if (worker?.isActive != true) worker = scope.launch { work() }
        wake.trySend(Unit)
    }

    /** Synthesizes one sentence at a time, always the earliest wanted one not yet started. */
    private suspend fun work() {
        while (true) {
            val speech = speeches.values.firstOrNull { it.job == null }
            if (speech == null) {
                wake.receive()
                continue
            }
            // A child job, so abandoning the sentence stops its synthesis but not this worker.
            val job = scope.launch { synthesize(speech) }
            speech.job = job
            job.join()
        }
    }

    private suspend fun synthesize(speech: Speech) {
        try {
            synthesizer.stream(speech.key.text, speech.key.params.voice, speech.key.params.rate) { chunk ->
                speech.frames += chunk.samples.size
                speech.audio.trySend(chunk)
            }
            speech.done = true
            speech.audio.close()
        } catch (e: CancellationException) {
            speech.audio.cancel()
            throw e
        } catch (e: TtsException) {
            speech.audio.close(e)
        } catch (e: Exception) {
            Log.w(TAG, "Offline synthesis failed: ${e.javaClass.simpleName}")
            speech.audio.close(TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, e.javaClass.simpleName))
        }
    }

    override suspend fun speak(sentence: TtsSentence, params: SpeechParams, onProgress: (SpeechProgress) -> Unit) {
        val key = Key(TtsText.normalize(sentence.text), params)
        val speech = speechFor(key)
        try {
            player.play(
                audio = speech.audio,
                totalFrames = { if (speech.done) speech.frames else null },
                onFraction = { onProgress(SpeechProgress(fraction = it)) },
            )
        } finally {
            // Heard, skipped or failed: a later attempt synthesizes it again.
            if (speeches[key] === speech) speeches.remove(key)
            speech.abandon()
        }
    }

    override fun pause(): Boolean {
        player.pause()
        return true
    }

    override fun resume() = player.resume()

    override suspend fun voices(): List<TtsVoice> = synthesizer.voices()

    override fun release() {
        speeches.values.forEach(Speech::abandon)
        speeches.clear()
        scope.cancel()
        player.release()
        synthesizer.sessionEnded()
    }

    private companion object {
        const val TAG = "ZenOfflineTts"

        /** The current sentence and two more: a cushion when one sentence is slow to synthesize. */
        const val DEFAULT_PREFETCH = 3

        /** The same cushion when dialogue voices cut sentences into short pieces. */
        const val PREFETCH_CHARS = 80
    }
}
