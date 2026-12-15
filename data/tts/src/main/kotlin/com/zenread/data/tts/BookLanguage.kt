package com.zenread.data.tts

import com.zenread.data.tts.offline.OfflineVoicePacks

/**
 * The writing system a book is mostly in, judged from its text: enough to pick a voice that can
 * read it. Books do not carry a reliable language tag (TXT, web articles), and counting
 * characters works for all of them.
 */
enum class BookScript(
    /** BCP-47 language for engines that take one (the system engine); null when unknown. */
    val languageTag: String?,
) {
    CHINESE("zh"),
    JAPANESE("ja"),
    KOREAN("ko"),

    /** Latin script with English's common little words. */
    ENGLISH("en"),

    /** Accented Latin, Cyrillic, Greek…: left to multilingual voices. */
    OTHER(null),
    ;

    companion object {
        /** Fewer letters than this say too little; the chosen voice is kept. */
        private const val MIN_LETTERS = 20

        private val latinWord = Regex("[A-Za-z]+")

        /** Words that make up a large share of any English text and are rare in other languages. */
        private val englishWords = setOf(
            "the", "and", "of", "to", "in", "is", "was", "that", "it", "he", "she", "his", "her",
            "with", "for", "had", "as", "you", "they", "but", "not", "be", "at", "on", "this", "which",
        )

        private fun isEnglish(texts: List<String>): Boolean {
            var words = 0
            var common = 0
            for (text in texts) {
                for (match in latinWord.findAll(text)) {
                    words++
                    if (match.value.lowercase() in englishWords) common++
                }
            }
            return words > 0 && common * 100 >= words * ENGLISH_SHARE_PERCENT
        }

        /** English prose runs 30–40 % such words; French or German with a stray "in" far less. */
        private const val ENGLISH_SHARE_PERCENT = 12

        /** Detects the script of [texts] (a few sentences or paragraphs); null when unsure. */
        fun detect(texts: List<String>): BookScript? {
            var han = 0
            var kana = 0
            var hangul = 0
            var latinish = 0
            for (text in texts) {
                var i = 0
                while (i < text.length) {
                    val cp = text.codePointAt(i)
                    i += Character.charCount(cp)
                    if (!Character.isLetter(cp)) continue
                    when (Character.UnicodeScript.of(cp)) {
                        Character.UnicodeScript.HAN -> han++
                        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                        Character.UnicodeScript.HANGUL -> hangul++
                        // Latin, Cyrillic, Greek…
                        else -> latinish++
                    }
                }
            }
            val cjk = han + kana
            return when {
                han + kana + hangul + latinish < MIN_LETTERS -> null
                // Japanese mixes kanji with plenty of kana; Chinese has almost none.
                kana > 0 && kana * 4 >= han && cjk >= latinish -> JAPANESE
                hangul > cjk && hangul >= latinish -> KOREAN
                // An English word is several letters, a Chinese one one or two characters.
                han * 3 >= latinish -> CHINESE
                // Accents don't tell French from English with loanwords (café, naïve); its
                // little words do.
                isEnglish(texts) -> ENGLISH
                else -> OTHER
            }
        }
    }
}

/**
 * The voice to read a book in [BookScript] with, given the one the user chose (for Chinese):
 * Edge and Kokoro switch to a voice of that language and the same gender; the system engine
 * drops the chosen voice and picks one by language; a voice already in the book's language and
 * OpenAI's (multilingual) voices are kept.
 */
object LanguageVoices {
    const val EDGE_EN_FEMALE = "en-US-EmmaMultilingualNeural"
    const val EDGE_EN_MALE = "en-US-AndrewMultilingualNeural"
    const val EDGE_JA_FEMALE = "ja-JP-NanamiNeural"
    const val EDGE_JA_MALE = "ja-JP-KeitaNeural"
    const val EDGE_KO_FEMALE = "ko-KR-SunHiNeural"
    const val EDGE_KO_MALE = "ko-KR-InJoonNeural"

    /** Kokoro's American English voice (the pack has three, all female). */
    private val KOKORO_EN = OfflineVoicePacks.KOKORO_ZH.voiceId(0)

    fun voiceFor(type: TtsEngineType, chosen: String?, script: BookScript?, female: Boolean): String? {
        if (script == null || script == BookScript.CHINESE) return chosen
        return when (type) {
            TtsEngineType.EDGE -> edgeVoice(chosen, script, female)
            TtsEngineType.OFFLINE -> offlineVoice(chosen, script)
            // A Chinese system voice reads English badly; the engine picks one by language instead.
            TtsEngineType.SYSTEM -> if (script.languageTag != null) null else chosen
            TtsEngineType.OPENAI -> chosen
        }
    }

    private fun edgeVoice(chosen: String?, script: BookScript, female: Boolean): String? {
        val prefix = when (script) {
            BookScript.JAPANESE -> "ja-"
            BookScript.KOREAN -> "ko-"
            BookScript.ENGLISH -> "en-"
            else -> null
        }
        // A voice picked in the advanced options for this language, or a multilingual one.
        if (chosen != null && (prefix != null && chosen.startsWith(prefix) || "Multilingual" in chosen)) return chosen
        return when (script) {
            BookScript.JAPANESE -> if (female) EDGE_JA_FEMALE else EDGE_JA_MALE
            BookScript.KOREAN -> if (female) EDGE_KO_FEMALE else EDGE_KO_MALE
            // Multilingual voices also read French, German, Russian… in their own accent.
            else -> if (female) EDGE_EN_FEMALE else EDGE_EN_MALE
        }
    }

    /** Kokoro reads English with an English voice; the other packs only speak Chinese. */
    private fun offlineVoice(chosen: String?, script: BookScript): String? {
        if (script != BookScript.ENGLISH) return chosen
        val pack = chosen?.let(OfflineVoicePacks::parseVoice)?.first
        return if (pack == OfflineVoicePacks.KOKORO_ZH) KOKORO_EN else chosen
    }

    /**
     * Whether the voice the user chose for [type] is female, to keep the gender in another
     * language. Unknown voices count as female, like the default.
     */
    fun isFemale(settings: TtsSettings, type: TtsEngineType): Boolean {
        val voice = settings.voiceFor(type) ?: return true
        TtsVoicePresets.all.firstOrNull { it.engine == type && it.voice == voice }?.female?.let { return it }
        if (type == TtsEngineType.OFFLINE) {
            OfflineVoicePacks.parseVoice(voice)?.let { (pack, sid) -> pack.speaker(sid)?.female?.let { return it } }
        }
        return true
    }
}
