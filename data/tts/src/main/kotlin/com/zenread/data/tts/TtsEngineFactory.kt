package com.zenread.data.tts

import android.content.Context
import com.zenread.data.tts.edge.EdgeTtsClient
import com.zenread.data.tts.offline.OfflineSynthesizer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Creates engines by type; each playback session owns (and releases) its engine. */
@Singleton
class TtsEngineFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val edge: EdgeTtsClient,
    private val openAi: OpenAiTtsClient,
    private val offline: OfflineSynthesizer,
) {
    fun create(type: TtsEngineType): TtsEngine = when (type) {
        TtsEngineType.SYSTEM -> SystemTtsEngine(context)
        // One sentence ahead is enough: synthesis is local, and each one costs CPU and battery.
        TtsEngineType.OFFLINE -> OnlineTtsEngine(offline, ClipPlayer(context), prefetchCount = 2)
        TtsEngineType.EDGE -> OnlineTtsEngine(edge, ClipPlayer(context))
        TtsEngineType.OPENAI -> OnlineTtsEngine(openAi, ClipPlayer(context))
    }

    /** Voices for the settings page, without starting a playback session. */
    suspend fun voices(type: TtsEngineType): List<TtsVoice> = when (type) {
        TtsEngineType.OFFLINE -> offline.voices()
        TtsEngineType.EDGE -> edge.voices()
        TtsEngineType.OPENAI -> openAi.voices()
        TtsEngineType.SYSTEM -> {
            val engine = SystemTtsEngine(context)
            try {
                engine.voices()
            } finally {
                engine.release()
            }
        }
    }
}
