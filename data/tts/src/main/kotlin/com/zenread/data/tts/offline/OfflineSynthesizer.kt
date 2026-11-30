package com.zenread.data.tts.offline

import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.zenread.data.tts.SpeechSynthesizer
import com.zenread.data.tts.TtsEngineType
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Offline neural speech with sherpa-onnx: Kokoro or Piper/VITS models from [OfflineModelStore],
 * one sentence at a time, returned as WAV for [com.zenread.data.tts.ClipPlayer].
 *
 * Only one model is loaded at a time (Kokoro takes ~200 MB of memory and a few seconds to load).
 * All native calls are serialized by [lock]; the model is freed a while after the last playback
 * session ends, or right away when its pack is deleted.
 */
@Singleton
class OfflineSynthesizer @Inject constructor(
    private val store: OfflineModelStore,
) : SpeechSynthesizer {
    override val type = TtsEngineType.OFFLINE

    private val lock = Mutex()
    private var loaded: Loaded? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleRelease: Job? = null

    private class Loaded(val pack: OfflineVoicePack, val tts: OfflineTts)

    init {
        store.beforeDelete = { pack -> lock.withLock { if (loaded?.pack?.id == pack.id) unloadLocked() } }
    }

    override suspend fun synthesize(text: String, voice: String?, rate: Float, pitch: Float): ByteArray {
        val (pack, sid) = resolve(voice)
        idleRelease?.cancel()
        return withContext(Dispatchers.Default) {
            lock.withLock {
                ensureActive()
                val tts = load(pack)
                val started = System.nanoTime()
                // One sentence takes a second or two, so it is not interrupted midway. (The callback
                // variant needs a JNI-visible `invoke([F)Integer` that desugared lambdas lack.)
                val audio = tts.generate(text, sid, rate.coerceIn(0.5f, 3f))
                ensureActive()
                val samples = audio.samples
                if (samples.isEmpty()) throw TtsException(TtsException.Reason.INVALID_AUDIO, "Model produced no audio")
                val seconds = samples.size.toFloat() / audio.sampleRate
                Log.d(TAG, "RTF %.2f for %.1fs of speech".format((System.nanoTime() - started) / 1e9f / seconds, seconds))
                Wav.encode(samples, audio.sampleRate)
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
        Log.d(TAG, "Loaded ${pack.id} in ${(System.nanoTime() - started) / 1_000_000} ms")
        loaded = Loaded(pack, tts)
        return tts
    }

    private fun unloadLocked() {
        loaded?.tts?.release()
        loaded = null
    }

    /** Chinese voices first (the packs are for Chinese books), each labelled with its pack. */
    override suspend fun voices(): List<TtsVoice> = store.installedPacks().flatMap { pack ->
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

    override fun sessionEnded() {
        idleRelease?.cancel()
        idleRelease = scope.launch {
            delay(IDLE_RELEASE_MS)
            withContext(NonCancellable) { lock.withLock { unloadLocked() } }
        }
    }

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
            // The reader already hands over one sentence at a time.
            maxNumSentences = 1,
        )
    }

    private companion object {
        const val TAG = "ZenOfflineTts"
        const val IDLE_RELEASE_MS = 2 * 60_000L
        val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}
