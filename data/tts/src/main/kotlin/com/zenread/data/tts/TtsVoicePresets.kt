package com.zenread.data.tts

import com.zenread.data.tts.offline.OfflineVoicePack
import com.zenread.data.tts.offline.OfflineVoicePacks

/**
 * A voice offered on the "pick a voice" list: one tap sets the engine and its voice. [key] is
 * stable and names the voice in the UI's string resources.
 */
data class TtsVoicePreset(
    val key: String,
    val engine: TtsEngineType,
    /** Engine voice id; null for the system engine's default. */
    val voice: String?,
    /** Offline voices need this pack downloaded first. */
    val pack: OfflineVoicePack? = null,
    val female: Boolean? = null,
)

/**
 * The voices most readers pick from. Online voices are Edge's Mandarin voices and keep auto mode
 * on (they fall back to an offline or system voice without a connection); offline and system
 * voices are picked by hand, since choosing them means "don't go online".
 */
object TtsVoicePresets {
    private fun edge(key: String, voice: String, female: Boolean) =
        TtsVoicePreset(key, TtsEngineType.EDGE, "zh-CN-$voice", female = female)

    val XIAOXIAO = edge("xiaoxiao", "XiaoxiaoNeural", female = true)
    val YUNXI = edge("yunxi", "YunxiNeural", female = false)
    val XIAOYI = edge("xiaoyi", "XiaoyiNeural", female = true)
    val YUNYANG = edge("yunyang", "YunyangNeural", female = false)
    val YUNJIAN = edge("yunjian", "YunjianNeural", female = false)
    val YUNXIA = edge("yunxia", "YunxiaNeural", female = false)

    val XIAOYA = offline("xiaoya", OfflineVoicePacks.PIPER_XIAOYA, OfflineVoicePacks.PIPER_XIAOYA.defaultSid)

    /** zf_001, the pack's default narrator. */
    val KOKORO_FEMALE = offline("kokoro_female", OfflineVoicePacks.KOKORO_ZH, OfflineVoicePacks.KOKORO_ZH.defaultSid)

    /** The first Chinese male voice, zm_009. */
    val KOKORO_MALE = offline(
        "kokoro_male",
        OfflineVoicePacks.KOKORO_ZH,
        OfflineVoicePacks.KOKORO_ZH.speakers.first { it.female == false && it.name.startsWith("zm_") }.sid,
    )

    val SYSTEM = TtsVoicePreset("system", TtsEngineType.SYSTEM, voice = null)

    val online: List<TtsVoicePreset> = listOf(XIAOXIAO, YUNXI, XIAOYI, YUNYANG, YUNJIAN, YUNXIA)
    val local: List<TtsVoicePreset> = listOf(XIAOYA, KOKORO_FEMALE, KOKORO_MALE, SYSTEM)
    val all: List<TtsVoicePreset> = online + local

    private fun offline(key: String, pack: OfflineVoicePack, sid: Int) =
        TtsVoicePreset(key, TtsEngineType.OFFLINE, pack.voiceId(sid), pack, pack.speaker(sid)?.female)

    /** [settings] after choosing [preset]. Other engines' voices and options stay as they are. */
    fun apply(settings: TtsSettings, preset: TtsVoicePreset): TtsSettings = when (preset.engine) {
        TtsEngineType.EDGE -> settings.copy(autoEngine = true, edgeVoice = preset.voice ?: TtsSettings.DEFAULT_EDGE_VOICE)
        TtsEngineType.OFFLINE -> settings.copy(autoEngine = false, engine = TtsEngineType.OFFLINE, offlineVoice = preset.voice)
        TtsEngineType.SYSTEM -> settings.copy(autoEngine = false, engine = TtsEngineType.SYSTEM)
        TtsEngineType.OPENAI -> settings.copy(autoEngine = false, engine = TtsEngineType.OPENAI, openAiVoice = preset.voice ?: settings.openAiVoice)
    }

    /**
     * The preset [settings] amount to, or null when they were set up in the advanced options
     * (another Edge or offline voice, OpenAI).
     */
    fun selected(settings: TtsSettings): TtsVoicePreset? {
        val engine = settings.primaryEngine
        return when (engine) {
            TtsEngineType.EDGE -> online.firstOrNull { it.voice == settings.edgeVoice }
            TtsEngineType.OFFLINE -> local.firstOrNull { it.engine == TtsEngineType.OFFLINE && it.voice == settings.offlineVoice }
            TtsEngineType.SYSTEM -> SYSTEM
            TtsEngineType.OPENAI -> null
        }
    }
}
