package com.zenread.data.tts.roles

import com.zenread.data.tts.BookScript
import com.zenread.data.tts.LanguageVoices
import com.zenread.data.tts.OpenAiTtsRequest
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineVoicePacks

/** How a role sounds: a voice of the engine, and a factor on the reader's pitch setting. */
data class VoiceStyle(val voice: String?, val pitch: Float = 1f) {
    /** [narration] spoken in this style; speed and language stay. */
    fun applyTo(narration: SpeechParams): SpeechParams =
        narration.copy(voice = voice, pitch = (narration.pitch * pitch).coerceIn(TtsSettings.PITCH_RANGE))
}

/** Everything the choice of a second voice depends on. */
data class VoiceContext(
    val engine: TtsEngineType,
    val settings: TtsSettings,
    /** The book's script when voices follow the book's language, as in [TtsSettings.speechParams]. */
    val script: BookScript?,
    /** What the engine offers, see [RoleVoices.catalog]. */
    val voices: List<TtsVoice>,
) {
    /** The narrator's voice id; null when the system engine picks one by itself. */
    val narrator: String? = run {
        val voice = settings.speechParams(engine, script).voice
        // Like the synthesizer: a voice that is not installed means the first pack's default.
        if (engine != TtsEngineType.OFFLINE || voices.any { it.id == voice }) {
            voice
        } else {
            voices.firstNotNullOfOrNull { OfflineVoicePacks.parseVoice(it.id) }?.first?.let { it.voiceId(it.defaultSid) }
        }
    }

    /** The book's script, when voices follow it. */
    val matchedScript: BookScript? get() = script.takeIf { settings.matchBookLanguage }

    val supportsPitch: Boolean get() = TtsSettings.supportsPitch(engine, settings.openAiModel)
}

/**
 * Which voices can speak next to the narrator. Pure. Everything stays inside the engine in use,
 * and offline inside the narrator's voice pack: only one model is loaded at a time, so switching
 * packs for every line of dialogue would stall.
 */
object RoleVoices {
    /** Dialogue in the narrator's own voice is raised this much, on engines that support pitch. */
    const val DIALOGUE_PITCH = 1.15f

    private const val FEMALE = "Female"
    private const val MALE = "Male"

    private fun edge(name: String, female: Boolean) =
        TtsVoice(
            id = name,
            name = name.substringAfterLast('-').removeSuffix("Neural").removeSuffix("Multilingual"),
            locale = name.substringBeforeLast('-'),
            gender = if (female) FEMALE else MALE,
        )

    /**
     * Edge's voices for the languages the app picks voices for. A fixed list, so choosing a
     * voice never waits for the network. The best one of each gender comes first.
     */
    val edgeVoices: List<TtsVoice> = listOf(
        edge("zh-CN-XiaoxiaoNeural", female = true),
        edge("zh-CN-YunxiNeural", female = false),
        edge("zh-CN-XiaoyiNeural", female = true),
        edge("zh-CN-YunjianNeural", female = false),
        edge("zh-CN-YunyangNeural", female = false),
        edge("zh-CN-YunxiaNeural", female = false),
        edge("zh-TW-HsiaoChenNeural", female = true),
        edge("zh-TW-YunJheNeural", female = false),
        edge("zh-TW-HsiaoYuNeural", female = true),
        edge(LanguageVoices.EDGE_EN_FEMALE, female = true),
        edge(LanguageVoices.EDGE_EN_MALE, female = false),
        edge("en-US-AvaMultilingualNeural", female = true),
        edge("en-US-BrianMultilingualNeural", female = false),
        edge("en-US-AriaNeural", female = true),
        edge("en-US-GuyNeural", female = false),
        edge("en-US-JennyNeural", female = true),
        edge("en-US-ChristopherNeural", female = false),
        edge("en-US-MichelleNeural", female = true),
        edge("en-US-EricNeural", female = false),
        edge(LanguageVoices.EDGE_JA_FEMALE, female = true),
        edge(LanguageVoices.EDGE_JA_MALE, female = false),
        edge(LanguageVoices.EDGE_KO_FEMALE, female = true),
        edge(LanguageVoices.EDGE_KO_MALE, female = false),
    )

    /** OpenAI's voices with a clear gender, the most common first. */
    private val openAiGenders = listOf(
        "nova" to FEMALE, "onyx" to MALE, "shimmer" to FEMALE, "echo" to MALE,
        "coral" to FEMALE, "ash" to MALE, "sage" to FEMALE, "verse" to MALE, "ballad" to MALE,
    )

    /** Voices the older speech models do not have. */
    private val notInLegacyModels = setOf("verse", "ballad")

    /** Fixed voice list of an online engine; null for the others, which have to be asked. */
    fun catalog(engine: TtsEngineType, settings: TtsSettings): List<TtsVoice>? = when (engine) {
        TtsEngineType.EDGE -> edgeVoices
        TtsEngineType.OPENAI -> openAiGenders
            .filterNot { OpenAiTtsRequest.isLegacyModel(settings.openAiModel) && it.first in notInLegacyModels }
            .map { (id, gender) -> TtsVoice(id = id, name = id.replaceFirstChar(Char::uppercase), locale = "", gender = gender) }
        TtsEngineType.SYSTEM, TtsEngineType.OFFLINE -> null
    }

    /** Voices that can speak next to the narrator: the book's language, never the narrator's own. */
    fun choices(context: VoiceContext): List<TtsVoice> {
        val narrator = context.narrator
        return when (context.engine) {
            TtsEngineType.EDGE -> context.voices.filter { it.id != narrator && sharesLanguage(it, narrator.orEmpty(), context) }
            // A compatible service has its own voice names; OpenAI's would be rejected there.
            TtsEngineType.OPENAI ->
                if (narrator in OpenAiTtsRequest.builtInVoices) context.voices.filter { it.id != narrator } else emptyList()
            TtsEngineType.OFFLINE -> {
                val own = context.voices.firstOrNull { it.id == narrator } ?: return emptyList()
                val pack = OfflineVoicePacks.parseVoice(own.id)?.first
                context.voices.filter { it.id != own.id && it.locale == own.locale && OfflineVoicePacks.parseVoice(it.id)?.first == pack }
            }
            TtsEngineType.SYSTEM -> systemChoices(context, narrator)
        }
    }

    private fun sharesLanguage(voice: TtsVoice, narrator: String, context: VoiceContext): Boolean = when {
        context.matchedScript == BookScript.ENGLISH -> voice.locale.startsWith("en-")
        // Reads a language the list has no other voice for.
        "Multilingual" in narrator -> "Multilingual" in voice.id
        else -> voice.locale.substringBefore('-') == narrator.substringBefore('-')
    }

    /**
     * Installed voices with the narrator's locale. Without a chosen narrator voice there is no
     * telling which one the engine speaks with, so the whole book language is offered.
     */
    private fun systemChoices(context: VoiceContext, narrator: String?): List<TtsVoice> {
        val own = context.voices.firstOrNull { it.id == narrator }
        val language = context.matchedScript?.languageTag ?: "zh"
        return context.voices.filter { voice ->
            // "…-language" is Google's alias for the default voice.
            !voice.id.endsWith("-language") && when (own) {
                null -> voice.locale.substringBefore('-') in setOf(language, "cmn".takeIf { language == "zh" })
                else -> speaker(voice.id) != speaker(own.id) && voice.locale == own.locale
            }
        }.sortedBy { it.requiresNetwork }.distinctBy { speaker(it.id) }
    }

    /** Google lists each voice twice, on the device and over the network. */
    private fun speaker(id: String) = id.removeSuffix("-local").removeSuffix("-network")

    /**
     * The voice for dialogue: the reader's pick, else one of the other gender, else any other
     * voice, else the narrator's at another pitch. Null when the engine cannot sound different.
     */
    fun dialogue(context: VoiceContext): VoiceStyle? {
        picked(context, context.settings.dialogueVoices[context.engine])?.let { return VoiceStyle(it) }
        val choices = choices(context)
        // Any of these could be the system's default voice, which may be the narrator's.
        val blind = context.engine == TtsEngineType.SYSTEM && context.narrator == null
        if (!blind) {
            val female = isFemale(context, context.narrator) != false
            val other = choices.firstOrNull { it.gender == if (female) MALE else FEMALE } ?: choices.firstOrNull()
            if (other != null) return VoiceStyle(other.id)
        }
        return if (context.supportsPitch) VoiceStyle(context.narrator, DIALOGUE_PITCH) else null
    }

    /**
     * A voice the reader picked, in the book's language; null when it is unset, gone, or would
     * sound like the narrator.
     */
    fun picked(context: VoiceContext, voice: String?): String? {
        if (voice == null) return null
        val spoken = LanguageVoices.voiceFor(context.engine, voice, context.matchedScript, isFemale(context, voice) != false)
        if (spoken == null || spoken == context.narrator) return null
        return when (context.engine) {
            TtsEngineType.EDGE, TtsEngineType.OPENAI -> spoken
            // Also keeps to the narrator's pack.
            TtsEngineType.OFFLINE -> spoken.takeIf { id -> choices(context).any { it.id == id } }
            TtsEngineType.SYSTEM -> spoken.takeIf { id -> context.voices.any { it.id == id } }
        }
    }

    /** Pitch factors for one voice playing several women or men. */
    private val FEMALE_PITCHES = listOf(DIALOGUE_PITCH, 1.3f)
    private val MALE_PITCHES = listOf(0.88f, 0.78f)
    private val SHARED_PITCHES = listOf(1f, 0.92f, 1.08f)

    /** Whether characters can sound different at all with this engine. */
    fun supportsCast(context: VoiceContext): Boolean = context.supportsPitch || choices(context).isNotEmpty()

    /**
     * The voice of a character: [picked] by the reader, or the [CastMember.ordinal]-th of the
     * engine's voices of that gender. It depends on nothing else, so a character keeps the
     * voice whoever else turns up. With more characters than voices they share, at another pitch
     * where the engine can. Null (read like any dialogue) while the gender is not known.
     */
    fun character(context: VoiceContext, member: CastMember, picked: String? = null): VoiceStyle? {
        val choices = choices(context)
        if (picked != null && choices.any { it.id == picked }) return VoiceStyle(picked)
        if (member.ordinal < 0) return null
        val female = when (member.gender) {
            SpeakerGender.FEMALE -> true
            SpeakerGender.MALE -> false
            SpeakerGender.UNKNOWN -> return null
        }
        val styles = when {
            choices.isNotEmpty() -> {
                val voices = voicesFor(female, choices)
                (if (context.supportsPitch) SHARED_PITCHES else listOf(1f)).flatMap { pitch -> voices.map { VoiceStyle(it.id, pitch) } }
            }
            context.supportsPitch -> (if (female) FEMALE_PITCHES else MALE_PITCHES).map { VoiceStyle(context.narrator, it) }
            else -> return null
        }
        return styles[member.ordinal % styles.size]
    }

    /** Voices of the gender; voices that do not say theirs are dealt out in turn. */
    private fun voicesFor(female: Boolean, choices: List<TtsVoice>): List<TtsVoice> =
        choices.filter { it.gender == if (female) FEMALE else MALE }
            .ifEmpty { choices.filter { it.gender == null }.filterIndexed { i, _ -> i % 2 == if (female) 0 else 1 } }
            .ifEmpty { choices }

    /** Null when the voice does not say. */
    private fun isFemale(context: VoiceContext, voice: String?): Boolean? =
        when ((context.voices.firstOrNull { it.id == voice } ?: edgeVoices.firstOrNull { it.id == voice })?.gender) {
            FEMALE -> true
            MALE -> false
            else -> null
        }
}
