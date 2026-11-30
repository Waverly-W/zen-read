package com.zenread.data.tts.offline

import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.zenread.data.tts.TtsException
import com.zenread.data.tts.TtsVoice
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A piece of synthesized speech: mono float samples in [-1, 1]. */
class PcmChunk(val samples: FloatArray, val sampleRate: Int)

/**
 * Offline neural speech with sherpa-onnx: Kokoro or Piper/VITS models from [OfflineModelStore].
 * Audio is handed out chunk by chunk (a clause or a few) as the model produces it, so playback
 * can start long before a whole sentence is done.
 *
 * Only one model is loaded at a time (Kokoro takes ~200 MB of memory and a second or more to load).
 * All native calls are serialized by [lock]; the model is freed a while after the last playback
 * session ends, or right away when its pack is deleted.
 */
@Singleton
class OfflineSynthesizer @Inject constructor(
    private val store: OfflineModelStore,
) {
    private val lock = Mutex()
    private var loaded: Loaded? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleRelease: Job? = null

    private class Loaded(val pack: OfflineVoicePack, val tts: OfflineTts)

    init {
        store.beforeDelete = { pack -> lock.withLock { if (loaded?.pack?.id == pack.id) unloadLocked() } }
    }

    /**
     * Synthesizes [text], passing each chunk to [onChunk] (on a background thread) as soon as it
     * exists. Cancelling the caller stops the model at the next chunk boundary.
     */
    suspend fun stream(text: String, voice: String?, rate: Float, onChunk: (PcmChunk) -> Unit) {
        val (pack, sid) = resolve(voice)
        idleRelease?.cancel()
        withContext(Dispatchers.Default) {
            lock.withLock {
                ensureActive()
                val tts = load(pack)
                val job = coroutineContext.job
                val sampleRate = tts.sampleRate()
                var frames = 0L
                var firstChunkNanos = 0L
                val started = System.nanoTime()
                tts.generateWithConfigAndCallback(
                    text,
                    generationConfig(pack, sid, rate),
                    ChunkCallback { samples ->
                        if (samples.isNotEmpty()) {
                            if (frames == 0L) firstChunkNanos = System.nanoTime() - started
                            frames += samples.size
                            onChunk(PcmChunk(samples, sampleRate))
                        }
                        job.isActive
                    },
                )
                ensureActive()
                if (frames == 0L) throw TtsException(TtsException.Reason.INVALID_AUDIO, "Model produced no audio")
                val seconds = frames.toFloat() / sampleRate
                Log.d(
                    TAG,
                    "RTF %.2f for %.1fs of speech, first audio after %d ms".format(
                        (System.nanoTime() - started) / 1e9f / seconds, seconds, firstChunkNanos / 1_000_000,
                    ),
                )
            }
        }
    }

    /** The configured voice, or the first downloaded pack's default when unset or gone. */
    private fun resolve(voice: String?): Pair<OfflineVoicePack, Int> {
        val installed = store.installedPacks()
        voice?.let(OfflineVoicePacks::parseVoice)?.let { (pack, sid) -> if (pack in installed) return pack to sid }
        val pack = installed.firstOrNull()
            ?: throw TtsException(TtsException.Reason.CONFIGURATION, "No offline voice pack downloaded")
        return pack to pack.defaultSid
    }

    private fun load(pack: OfflineVoicePack): OfflineTts {
        loaded?.let { if (it.pack.id == pack.id) return it.tts else unloadLocked() }
        val dir = store.directory(pack)
            ?: throw TtsException(TtsException.Reason.CONFIGURATION, "Voice pack ${pack.id} is not installed")
        val started = System.nanoTime()
        val tts = try {
            OfflineTts(assetManager = null, config = config(pack, dir))
        } catch (e: LinkageError) {
            // No native library for this ABI, or it failed to load.
            throw TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, "sherpa-onnx unavailable: ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            throw TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, "Model failed to load: ${e.javaClass.simpleName}")
        }
        Log.d(TAG, "Loaded ${pack.id} in ${(System.nanoTime() - started) / 1_000_000} ms with $THREADS threads")
        loaded = Loaded(pack, tts)
        return tts
    }

    private fun unloadLocked() {
        loaded?.tts?.release()
        loaded = null
    }

    /** Chinese voices first (the packs are for Chinese books), each labelled with its pack. */
    suspend fun voices(): List<TtsVoice> = store.installedPacks().flatMap { pack ->
        pack.speakers
            .sortedBy { if (pack.isChinese(it)) 0 else 1 }
            .map { speaker ->
                TtsVoice(
                    id = pack.voiceId(speaker.sid),
                    name = if (pack.speakers.size == 1) speaker.name else "${pack.label} ${speaker.name}",
                    locale = if (pack.isChinese(speaker)) "zh-CN" else "en-US",
                    gender = when (speaker.female) {
                        true -> "Female"
                        false -> "Male"
                        null -> null
                    },
                )
            }
    }

    /** The playback session ended: free the model after a while unless another one starts. */
    fun sessionEnded() {
        idleRelease?.cancel()
        idleRelease = scope.launch {
            delay(IDLE_RELEASE_MS)
            withContext(NonCancellable) { lock.withLock { unloadLocked() } }
        }
    }

    private fun generationConfig(pack: OfflineVoicePack, sid: Int, rate: Float) = GenerationConfig(
        sid = sid,
        speed = rate.coerceIn(0.5f, 3f),
        extra = when (pack.kind) {
            // Kokoro cuts text at every punctuation mark and, by default, after 20 words (each
            // Chinese character counts as one), synthesizing each piece on its own. 20 characters
            // without a comma is a common Chinese clause, and cutting it mid-phrase breaks the
            // intonation; 40 keeps clauses whole while staying far below the model's token limit.
            OfflineModelKind.KOKORO -> mapOf("max_words_in_sentence" to "40")
            OfflineModelKind.VITS -> emptyMap()
        },
    )

    private fun config(pack: OfflineVoicePack, dir: File): OfflineTtsConfig {
        fun path(name: String?) = name?.let { File(dir, it).absolutePath }.orEmpty()
        val files = pack.files
        val lexicon = files.lexicons.joinToString(",") { path(it) }
        val model = when (pack.kind) {
            OfflineModelKind.KOKORO -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = path(files.model),
                    voices = path(files.voices),
                    tokens = path(files.tokens),
                    lexicon = lexicon,
                ),
                numThreads = THREADS,
                provider = "cpu",
            )
            OfflineModelKind.VITS -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = path(files.model),
                    tokens = path(files.tokens),
                    lexicon = lexicon,
                    dataDir = path(files.espeakData),
                    dictDir = path(files.dictDir),
                ),
                numThreads = THREADS,
                provider = "cpu",
            )
        }
        return OfflineTtsConfig(
            model = model,
            ruleFsts = files.ruleFsts.joinToString(",") { path(it) },
            maxNumSentences = when (pack.kind) {
                // Kokoro always works clause by clause (and warns about any other value).
                OfflineModelKind.KOKORO -> 1
                // VITS splits at commas too; synthesizing a sentence's clauses together keeps its
                // intonation instead of ending every clause like a sentence. Piper is fast enough
                // that waiting for the whole sentence costs little.
                OfflineModelKind.VITS -> VITS_CLAUSES_PER_PASS
            },
        )
    }

    private companion object {
        const val TAG = "ZenOfflineTts"
        const val IDLE_RELEASE_MS = 2 * 60_000L
        const val VITS_CLAUSES_PER_PASS = 8
        val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

/**
 * The chunk callback handed to sherpa-onnx. Its JNI code looks up `invoke([F)Ljava/lang/Integer;`,
 * which a named class implementing the function type has but a desugared lambda lacks. Returning
 * 0 stops generation. Kept by name in `consumer-rules.pro`.
 */
internal class ChunkCallback(private val onChunk: (FloatArray) -> Boolean) : (FloatArray) -> Int {
    override fun invoke(samples: FloatArray): Int = if (onChunk(samples)) 1 else 0
}
