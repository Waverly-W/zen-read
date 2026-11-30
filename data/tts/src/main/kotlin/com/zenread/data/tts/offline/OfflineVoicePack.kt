package com.zenread.data.tts.offline

/** Which sherpa-onnx model family a pack holds; decides how its files are wired up. */
enum class OfflineModelKind { KOKORO, VITS }

/** One speaker inside a pack. [sid] is the model's speaker index. */
data class OfflineSpeaker(val sid: Int, val name: String, val female: Boolean?)

/**
 * A downloadable voice pack: one sherpa-onnx release archive (`.tar.bz2`) unpacked into its own
 * directory. Archives are pinned by size and SHA-256; packs are never bundled with the app.
 */
data class OfflineVoicePack(
    val id: String,
    /** Short model name shown before speaker names in the voice list. */
    val label: String,
    val kind: OfflineModelKind,
    val url: String,
    val sha256: String,
    val downloadBytes: Long,
    /** Space the unpacked files take, for the "not enough storage" check. */
    val installBytes: Long,
    /** Top-level directory inside the archive; its contents become the pack directory. */
    val archiveRoot: String,
    /** Paths inside [archiveRoot] that this app never reads and so does not unpack. */
    val skippedPaths: List<String> = emptyList(),
    val speakers: List<OfflineSpeaker>,
    val defaultSid: Int,
    /** Files relative to the pack directory. */
    val files: Files,
) {
    data class Files(
        val model: String,
        val tokens: String = "tokens.txt",
        /** Kokoro only. */
        val voices: String? = null,
        /** espeak-ng data, for models that phonemize with it (sherpa-onnx 2 Kokoro uses lexicons instead). */
        val espeakData: String? = null,
        /** Comma-separated, as sherpa-onnx expects. */
        val lexicons: List<String> = emptyList(),
        /** Text normalization rules (numbers, dates, phone numbers), applied in order. */
        val ruleFsts: List<String> = emptyList(),
        /** Jieba dictionary directory for Chinese word segmentation. */
        val dictDir: String? = null,
    )

    fun speaker(sid: Int): OfflineSpeaker? = speakers.firstOrNull { it.sid == sid }

    fun voiceId(sid: Int): String = "$id/$sid"

    /** Kokoro's Chinese speakers are named `zf_…`/`zm_…`; single-voice packs are all Chinese here. */
    fun isChinese(speaker: OfflineSpeaker): Boolean = kind == OfflineModelKind.VITS || speaker.name.startsWith("z")
}

/** The packs offered in settings. Adding one only needs an entry here. */
object OfflineVoicePacks {
    private const val RELEASES = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"

    /**
     * Kokoro-82M v1.1-zh (hexgrad, Apache-2.0), int8. Speaker order is the model's: three English
     * voices, then 55 Chinese female and 45 Chinese male voices.
     */
    val KOKORO_ZH = OfflineVoicePack(
        id = "kokoro-zh-v1_1-int8",
        label = "Kokoro",
        kind = OfflineModelKind.KOKORO,
        url = "$RELEASES/kokoro-int8-multi-lang-v1_1.tar.bz2",
        sha256 = "259c9c8bc906d6078e4e0570421885dabb68b539c2f970fcbb890a58eeaf3e9c",
        downloadBytes = 147_052_523,
        installBytes = 170_000_000,
        archiveRoot = "kokoro-int8-multi-lang-v1_1",
        // sherpa-onnx 2 phonemizes Kokoro from the lexicons; espeak data and the jieba dictionary
        // are leftovers of older versions, and British English is not offered.
        skippedPaths = listOf("espeak-ng-data", "dict", "lexicon-gb-en.txt"),
        speakers = kokoroSpeakers(),
        // zf_001 (sid 3): a calm female narrator; the English voices come first in the model.
        defaultSid = 3,
        files = OfflineVoicePack.Files(
            model = "model.int8.onnx",
            voices = "voices.bin",
            lexicons = listOf("lexicon-us-en.txt", "lexicon-zh.txt"),
            ruleFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst"),
        ),
    )

    /**
     * Piper "xiao_ya" (VITS, one female voice), int8. Small and fast; its training data
     * (Biaobei/BZNSYP) is licensed for non-commercial use only.
     */
    val PIPER_XIAOYA = OfflineVoicePack(
        id = "piper-zh-xiaoya-int8",
        label = "Piper",
        kind = OfflineModelKind.VITS,
        url = "$RELEASES/vits-piper-zh_CN-xiao_ya-medium-int8.tar.bz2",
        sha256 = "eab027e194e70289233cf12308373611fa4e2e96ef2d97354ef433ab663d831f",
        downloadBytes = 14_016_124,
        installBytes = 21_000_000,
        archiveRoot = "vits-piper-zh_CN-xiao_ya-medium-int8",
        speakers = listOf(OfflineSpeaker(0, "小雅 Xiaoya", female = true)),
        defaultSid = 0,
        files = OfflineVoicePack.Files(
            model = "zh_CN-xiao_ya-medium.onnx",
            lexicons = listOf("lexicon.txt"),
            ruleFsts = listOf("phone.fst", "date.fst", "number.fst"),
        ),
    )

    val all: List<OfflineVoicePack> = listOf(KOKORO_ZH, PIPER_XIAOYA)

    fun byId(id: String): OfflineVoicePack? = all.firstOrNull { it.id == id }

    /** Splits a voice id from [OfflineVoicePack.voiceId]; null when malformed or unknown. */
    fun parseVoice(voiceId: String): Pair<OfflineVoicePack, Int>? {
        val pack = byId(voiceId.substringBeforeLast('/', "")) ?: return null
        val sid = voiceId.substringAfterLast('/').toIntOrNull() ?: return null
        return if (pack.speaker(sid) != null) pack to sid else null
    }

    private fun kokoroSpeakers(): List<OfflineSpeaker> {
        val english = listOf(
            OfflineSpeaker(0, "Maple", female = true),
            OfflineSpeaker(1, "Sol", female = true),
            OfflineSpeaker(2, "Vale", female = true),
        )
        val female = listOf(
            1, 2, 3, 4, 5, 6, 7, 8, 17, 18, 19, 21, 22, 23, 24, 26, 27, 28, 32, 36, 38, 39, 40, 42, 43, 44, 46, 47,
            48, 49, 51, 59, 60, 67, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 83, 84, 85, 86, 87, 88, 90, 92, 93, 94, 99,
        )
        val male = listOf(
            9, 10, 11, 12, 13, 14, 15, 16, 20, 25, 29, 30, 31, 33, 34, 35, 37, 41, 45, 50, 52, 53, 54, 55, 56, 57, 58,
            61, 62, 63, 64, 65, 66, 68, 69, 80, 81, 82, 89, 91, 95, 96, 97, 98, 100,
        )
        var sid = english.size
        val chinese = female.map { OfflineSpeaker(sid++, "zf_%03d".format(it), female = true) } +
            male.map { OfflineSpeaker(sid++, "zm_%03d".format(it), female = false) }
        return english + chinese
    }
}
