package com.zenread.data.tts

/**
 * Speech engines. [online] engines synthesize audio over the network and read whole paragraphs;
 * [OFFLINE] runs a downloaded neural model (sherpa-onnx) on the device, sentence by sentence.
 */
enum class TtsEngineType(val online: Boolean) {
    SYSTEM(online = false),
    OFFLINE(online = false),
    EDGE(online = true),
    OPENAI(online = true),
}

data class TtsVoice(
    /** Engine-specific identifier passed back to the engine (Edge `ShortName`, system voice name…). */
    val id: String,
    val name: String,
    /** BCP-47 language tag, may be empty. */
    val locale: String,
    val gender: String? = null,
    /** System voices that need a network connection. */
    val requiresNetwork: Boolean = false,
)

/** One unit of speech produced by the text source, usually a sentence. */
data class TtsSentence(
    val text: String,
    /** Position in the book; used to highlight the sentence and follow it with the page. */
    val cfi: String? = null,
    /** Section (spine item) the sentence belongs to; drives the end-of-chapter sleep timer. */
    val section: Int? = null,
)

/** Sleep timer choices. [minutes] of 0 means off; [END_OF_CHAPTER] stops when the chapter ends. */
data class SleepTimerOption(val minutes: Int) {
    companion object {
        const val OFF = 0
        const val END_OF_CHAPTER = -1
        val choices = listOf(OFF, 15, 30, 45, 60, 90, END_OF_CHAPTER)
    }
}

data class TtsSettings(
    /**
     * Picks the engine by itself: Edge when online, then a downloaded offline voice, then the
     * system engine (see [AutoEngineOrder]); a failing engine hands over to the next one.
     * When false, [engine] is used and failures pause playback.
     */
    val autoEngine: Boolean = true,
    /** The engine chosen by hand; used when [autoEngine] is off. */
    val engine: TtsEngineType = TtsEngineType.SYSTEM,
    /**
     * Package of the installed TTS engine to use for [TtsEngineType.SYSTEM]; null follows the
     * engine chosen in the system settings. An engine that was uninstalled falls back the same way.
     */
    val systemEngine: String? = null,
    /** System voice name (of [systemEngine]); null follows that engine's default. */
    val systemVoice: String? = null,
    val edgeVoice: String = DEFAULT_EDGE_VOICE,
    /** Base URL of an OpenAI-compatible API, e.g. `https://api.openai.com/v1`. */
    val openAiBaseUrl: String = DEFAULT_OPENAI_BASE_URL,
    val openAiModel: String = DEFAULT_OPENAI_MODEL,
    val openAiVoice: String = DEFAULT_OPENAI_VOICE,
    /** Offline voice as `<pack id>/<speaker id>`; null uses the first downloaded pack's default. */
    val offlineVoice: String? = null,
    /** 1.0 is normal speed. */
    val rate: Float = 1f,
    /** 1.0 is normal pitch. Not every engine supports it, see [supportsPitch]. */
    val pitch: Float = 1f,
    /** Default sleep timer, see [SleepTimerOption]. */
    val sleepTimerMinutes: Int = SleepTimerOption.OFF,
    /** Books in English, Japanese, Korean… are read with a voice of that language (see [LanguageVoices]). */
    val matchBookLanguage: Boolean = true,
    /** Reads quoted dialogue in another voice than the narration (docs/multi-voice.md). */
    val dialogueVoice: Boolean = false,
    /** The dialogue voice picked for each engine; an engine without one picks it by itself. */
    val dialogueVoices: Map<TtsEngineType, String> = emptyMap(),
    /**
     * With [dialogueVoice]: a voice for each character. Sends the text around the reading
     * position to the reader's AI provider, so it is only ever turned on by hand.
     */
    val castVoices: Boolean = false,
) {
    /** Voice for the selected engine; null means the engine default. */
    val voice: String? get() = voiceFor(engine)

    /** The voice chosen for [type]; null means that engine's default. */
    fun voiceFor(type: TtsEngineType): String? = when (type) {
        TtsEngineType.SYSTEM -> systemVoice
        TtsEngineType.OFFLINE -> offlineVoice
        TtsEngineType.EDGE -> edgeVoice
        TtsEngineType.OPENAI -> openAiVoice
    }

    /**
     * What [type] speaks with for a book in [script]: the chosen voice, or one of the book's
     * language when [matchBookLanguage] is on.
     */
    fun speechParams(type: TtsEngineType, script: BookScript? = null): SpeechParams {
        val matched = script.takeIf { matchBookLanguage }
        val voice = LanguageVoices.voiceFor(type, voiceFor(type), matched, LanguageVoices.isFemale(this, type))
        return SpeechParams(voice, rate, pitch, language = matched?.languageTag)
    }

    /** The engine whose voice and options the settings page shows: Edge stands for auto mode. */
    val primaryEngine: TtsEngineType get() = if (autoEngine) TtsEngineType.EDGE else engine

    companion object {
        const val DEFAULT_EDGE_VOICE = "zh-CN-XiaoxiaoNeural"
        const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini-tts"
        const val DEFAULT_OPENAI_VOICE = "alloy"
        val RATE_RANGE = 0.5f..3f
        val PITCH_RANGE = 0.5f..2f

        /** OpenAI only follows pitch through model instructions, which legacy models ignore. */
        fun supportsPitch(engine: TtsEngineType, openAiModel: String): Boolean = when (engine) {
            TtsEngineType.SYSTEM, TtsEngineType.EDGE -> true
            TtsEngineType.OFFLINE -> false
            TtsEngineType.OPENAI -> !OpenAiTtsRequest.isLegacyModel(openAiModel)
        }
    }
}

/** Raised for failures the user can act on (missing key, HTTP errors, no voice data). */
class TtsException(val reason: Reason, message: String, val statusCode: Int? = null) : Exception(message) {
    enum class Reason { CONFIGURATION, NETWORK, HTTP, ENGINE_UNAVAILABLE, INVALID_AUDIO }
}
