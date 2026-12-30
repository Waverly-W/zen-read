package com.zenread.data.tts

import android.content.Context
import com.zenread.data.tts.edge.EdgeTtsClient
import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.OfflineSynthesizer
import com.zenread.data.tts.offline.OfflineTtsEngine
import com.zenread.data.tts.offline.PcmPlayer
import com.zenread.data.tts.roles.RoleVoices
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Creates engines by type; each playback session owns (and releases) its engine. */
@Singleton
class TtsEngineFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val edge: EdgeTtsClient,
    private val openAi: OpenAiTtsClient,
    private val offline: OfflineSynthesizer,
    private val offlineModels: OfflineModelStore,
    private val network: NetworkStatus,
) {
    /**
     * Engines to try for [settings], best first: the chosen engine alone, or in auto mode the
     * [AutoEngineOrder] for the current network and downloaded voices.
     */
    suspend fun candidates(settings: TtsSettings): List<TtsEngineType> {
        if (!settings.autoEngine) return listOf(settings.engine)
        val installed = withContext(Dispatchers.IO) { offlineModels.installedPacks().isNotEmpty() }
        return AutoEngineOrder.order(online = network.isOnline(), offlineVoiceInstalled = installed)
    }

    /** An engine of [type] (the selected one by default), configured from [settings]. */
    fun create(settings: TtsSettings, type: TtsEngineType = settings.engine): TtsEngine = when (type) {
        TtsEngineType.SYSTEM -> SystemTtsEngine(context, settings.systemEngine)
        TtsEngineType.OFFLINE -> OfflineTtsEngine(offline, PcmPlayer())
        TtsEngineType.EDGE -> OnlineTtsEngine(edge, ClipPlayer(context))
        TtsEngineType.OPENAI -> OnlineTtsEngine(openAi, ClipPlayer(context))
    }

    /**
     * Voices for the settings page, without starting a playback session. [systemEngine] is the
     * package of the system engine to ask ([TtsSettings.systemEngine]).
     */
    suspend fun voices(type: TtsEngineType, systemEngine: String? = null): List<TtsVoice> = when (type) {
        TtsEngineType.OFFLINE -> offline.voices()
        TtsEngineType.EDGE -> edge.voices()
        TtsEngineType.OPENAI -> openAi.voices()
        TtsEngineType.SYSTEM -> {
            val engine = SystemTtsEngine(context, systemEngine)
            try {
                engine.voices()
            } finally {
                engine.release()
            }
        }
    }

    /** Voices a second speaker can be picked from ([RoleVoices]); online engines have a fixed list. */
    suspend fun roleVoices(type: TtsEngineType, settings: TtsSettings): List<TtsVoice> =
        RoleVoices.catalog(type, settings) ?: voices(type, settings.systemEngine)

    /** Installed TTS engines that [TtsEngineType.SYSTEM] can use. */
    suspend fun systemEngines(): List<SystemTtsEngineInfo> = withContext(Dispatchers.IO) {
        SystemTtsEngines.installed(context)
    }

    /** Package of the engine chosen in the system settings, or null when unknown. */
    fun systemDefaultEngine(): String? = SystemTtsEngines.systemDefault(context)
}
