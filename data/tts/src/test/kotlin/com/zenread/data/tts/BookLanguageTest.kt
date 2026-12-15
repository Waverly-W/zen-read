package com.zenread.data.tts

import com.zenread.data.tts.offline.OfflineVoicePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookLanguageTest {
    private fun detect(vararg texts: String) = BookScript.detect(texts.toList())

    @Test
    fun `scripts are told apart`() {
        assertEquals(BookScript.CHINESE, detect("子曰：学而时习之，不亦说乎？有朋自远方来，不亦乐乎？"))
        assertEquals(BookScript.JAPANESE, detect("吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。"))
        assertEquals(BookScript.KOREAN, detect("나는 고양이로소이다. 이름은 아직 없다. 어디서 태어났는지 전혀 모르겠다."))
        assertEquals(BookScript.ENGLISH, detect("It was the best of times, it was the worst of times, it was the age of wisdom."))
        assertEquals(BookScript.OTHER, detect("Все счастливые семьи похожи друг на друга, каждая несчастливая семья несчастлива по-своему."))
        assertEquals(BookScript.OTHER, detect("Longtemps, je me suis couché de bonne heure. Parfois, à peine ma bougie éteinte, mes yeux se fermaient si vite."))
    }

    @Test
    fun `a Chinese book with English words stays Chinese`() {
        assertEquals(BookScript.CHINESE, detect("他打开 MacBook，登录 GitHub，然后在 Terminal 里输入了一行 git status 命令，看了看结果。"))
    }

    @Test
    fun `an English book quoting a little Chinese stays English`() {
        assertEquals(BookScript.ENGLISH, detect("The sign above the door read 茶馆, which the locals pronounced cha guan, meaning teahouse, and nobody ever questioned it."))
    }

    @Test
    fun `a few accented letters are still English`() {
        assertEquals(BookScript.ENGLISH, detect("She ordered a café au lait and read her naïve résumé again, then sighed at the window for a long while."))
    }

    @Test
    fun `too little text says nothing`() {
        assertNull(detect("第一章"))
        assertNull(detect("Chapter 1", "***"))
    }

    @Test
    fun `Edge switches to a voice of the book's language and gender`() {
        val v = LanguageVoices
        assertEquals(v.EDGE_EN_FEMALE, v.voiceFor(TtsEngineType.EDGE, "zh-CN-XiaoxiaoNeural", BookScript.ENGLISH, female = true))
        assertEquals(v.EDGE_EN_MALE, v.voiceFor(TtsEngineType.EDGE, "zh-CN-YunxiNeural", BookScript.ENGLISH, female = false))
        assertEquals(v.EDGE_JA_MALE, v.voiceFor(TtsEngineType.EDGE, "zh-CN-YunxiNeural", BookScript.JAPANESE, female = false))
        assertEquals(v.EDGE_KO_FEMALE, v.voiceFor(TtsEngineType.EDGE, "zh-CN-XiaoxiaoNeural", BookScript.KOREAN, female = true))
        assertEquals(v.EDGE_EN_FEMALE, v.voiceFor(TtsEngineType.EDGE, "zh-CN-XiaoxiaoNeural", BookScript.OTHER, female = true))
    }

    @Test
    fun `a voice already fit for the book is kept`() {
        val v = LanguageVoices
        assertEquals("zh-CN-YunxiNeural", v.voiceFor(TtsEngineType.EDGE, "zh-CN-YunxiNeural", BookScript.CHINESE, female = false))
        assertEquals("zh-CN-YunxiNeural", v.voiceFor(TtsEngineType.EDGE, "zh-CN-YunxiNeural", null, female = false))
        assertEquals("en-GB-SoniaNeural", v.voiceFor(TtsEngineType.EDGE, "en-GB-SoniaNeural", BookScript.ENGLISH, female = true))
        assertEquals("en-US-AvaMultilingualNeural", v.voiceFor(TtsEngineType.EDGE, "en-US-AvaMultilingualNeural", BookScript.OTHER, female = true))
        assertEquals("nova", v.voiceFor(TtsEngineType.OPENAI, "nova", BookScript.ENGLISH, female = true))
    }

    @Test
    fun `offline voices switch only where the pack speaks the language`() {
        val v = LanguageVoices
        val kokoro = OfflineVoicePacks.KOKORO_ZH.voiceId(10)
        val xiaoya = OfflineVoicePacks.PIPER_XIAOYA.voiceId(0)
        assertEquals(OfflineVoicePacks.KOKORO_ZH.voiceId(0), v.voiceFor(TtsEngineType.OFFLINE, kokoro, BookScript.ENGLISH, female = true))
        assertEquals(kokoro, v.voiceFor(TtsEngineType.OFFLINE, kokoro, BookScript.JAPANESE, female = true))
        assertEquals(xiaoya, v.voiceFor(TtsEngineType.OFFLINE, xiaoya, BookScript.ENGLISH, female = true))
    }

    @Test
    fun `the system engine picks by language instead of the chosen voice`() {
        assertNull(LanguageVoices.voiceFor(TtsEngineType.SYSTEM, "cmn-cn-x-ccc-local", BookScript.ENGLISH, female = true))
        assertEquals("x", LanguageVoices.voiceFor(TtsEngineType.SYSTEM, "x", BookScript.OTHER, female = true))
    }

    @Test
    fun `speech params follow the setting`() {
        val settings = TtsSettings(edgeVoice = TtsVoicePresets.YUNYANG.voice!!)
        val matched = settings.speechParams(TtsEngineType.EDGE, BookScript.ENGLISH)
        assertEquals(LanguageVoices.EDGE_EN_MALE, matched.voice)
        assertEquals("en", matched.language)
        val off = settings.copy(matchBookLanguage = false).speechParams(TtsEngineType.EDGE, BookScript.ENGLISH)
        assertEquals(TtsVoicePresets.YUNYANG.voice, off.voice)
        assertNull(off.language)
    }

    @Test
    fun `gender comes from the preset or the offline speaker`() {
        assertEquals(false, LanguageVoices.isFemale(TtsSettings(edgeVoice = "zh-CN-YunjianNeural"), TtsEngineType.EDGE))
        assertEquals(true, LanguageVoices.isFemale(TtsSettings(edgeVoice = "zh-CN-unknown"), TtsEngineType.EDGE))
        val male = OfflineVoicePacks.KOKORO_ZH.speakers.last { it.female == false }
        assertEquals(false, LanguageVoices.isFemale(TtsSettings(offlineVoice = OfflineVoicePacks.KOKORO_ZH.voiceId(male.sid)), TtsEngineType.OFFLINE))
    }
}
