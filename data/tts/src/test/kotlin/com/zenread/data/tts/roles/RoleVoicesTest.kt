package com.zenread.data.tts.roles

import com.zenread.data.tts.BookScript
import com.zenread.data.tts.LanguageVoices
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineVoicePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleVoicesTest {
    private fun context(
        engine: TtsEngineType,
        settings: TtsSettings = TtsSettings(),
        script: BookScript? = BookScript.CHINESE,
        voices: List<TtsVoice> = RoleVoices.catalog(engine, settings).orEmpty(),
    ) = VoiceContext(engine, settings, script, voices)

    private fun picks(engine: TtsEngineType, voice: String) = TtsSettings(dialogueVoices = mapOf(engine to voice))

    private val kokoro = OfflineVoicePacks.KOKORO_ZH.let { pack ->
        pack.speakers.map {
            TtsVoice(pack.voiceId(it.sid), it.name, if (pack.isChinese(it)) "zh-CN" else "en-US", if (it.female == true) "Female" else "Male")
        }
    }
    private val xiaoya = TtsVoice(OfflineVoicePacks.PIPER_XIAOYA.voiceId(0), "Xiaoya", "zh-CN", "Female")

    @Test
    fun `edge answers a woman with a man and the other way round`() {
        assertEquals("zh-CN-YunxiNeural", RoleVoices.dialogue(context(TtsEngineType.EDGE))?.voice)
        assertEquals("zh-CN-XiaoxiaoNeural", RoleVoices.dialogue(context(TtsEngineType.EDGE, TtsSettings(edgeVoice = "zh-CN-YunxiNeural")))?.voice)
    }

    @Test
    fun `a picked voice is used unless it is the narrator's`() {
        assertEquals("zh-CN-XiaoyiNeural", RoleVoices.dialogue(context(TtsEngineType.EDGE, picks(TtsEngineType.EDGE, "zh-CN-XiaoyiNeural")))?.voice)
        assertEquals("zh-CN-YunxiNeural", RoleVoices.dialogue(context(TtsEngineType.EDGE, picks(TtsEngineType.EDGE, "zh-CN-XiaoxiaoNeural")))?.voice)
    }

    @Test
    fun `foreign books get two voices of their language`() {
        for (script in listOf(BookScript.ENGLISH, BookScript.JAPANESE, BookScript.KOREAN, BookScript.OTHER)) {
            // Two women picked for Chinese would both become the same foreign voice.
            for (settings in listOf(TtsSettings(), picks(TtsEngineType.EDGE, "zh-CN-XiaoyiNeural"))) {
                val context = context(TtsEngineType.EDGE, settings, script)
                val voice = RoleVoices.dialogue(context)?.voice
                assertTrue("$script $voice", voice != null && voice != context.narrator && !voice.startsWith("zh-"))
            }
        }
        assertEquals(LanguageVoices.EDGE_EN_MALE, RoleVoices.dialogue(context(TtsEngineType.EDGE, script = BookScript.OTHER))?.voice)
    }

    @Test
    fun `kokoro stays inside its pack`() {
        val context = context(TtsEngineType.OFFLINE, voices = kokoro + xiaoya)
        assertEquals(OfflineVoicePacks.KOKORO_ZH.voiceId(3), context.narrator)
        assertEquals(kokoro.first { it.name.startsWith("zm_") }.id, RoleVoices.dialogue(context)?.voice)
        assertFalse(RoleVoices.choices(context).any { it.id == xiaoya.id || it.locale == "en-US" })
        assertNull(RoleVoices.picked(context, xiaoya.id))
    }

    @Test
    fun `english kokoro books switch to another english speaker`() {
        val settings = TtsSettings(offlineVoice = OfflineVoicePacks.KOKORO_ZH.voiceId(3))
        val context = context(TtsEngineType.OFFLINE, settings, BookScript.ENGLISH, kokoro)
        assertEquals(OfflineVoicePacks.KOKORO_ZH.voiceId(0), context.narrator)
        assertEquals(OfflineVoicePacks.KOKORO_ZH.voiceId(1), RoleVoices.dialogue(context)?.voice)
    }

    @Test
    fun `a single offline voice cannot sound different`() {
        assertNull(RoleVoices.dialogue(context(TtsEngineType.OFFLINE, voices = listOf(xiaoya))))
        assertNull(RoleVoices.dialogue(context(TtsEngineType.OFFLINE, voices = emptyList())))
    }

    @Test
    fun `the system engine changes pitch without a usable second voice`() {
        fun voice(id: String, locale: String = "zh-CN") = TtsVoice(id, id, locale)
        val voices = listOf(voice("cmn-cn-x-ccc-local"), voice("cmn-cn-x-ccc-network"), voice("cmn-cn-x-ssa-local"), voice("zh-CN-language"), voice("en", "en-US"))
        // The default voice is unknown: any other could be the same one.
        assertEquals(VoiceStyle(null, RoleVoices.DIALOGUE_PITCH), RoleVoices.dialogue(context(TtsEngineType.SYSTEM, voices = voices)))
        val chosen = TtsSettings(systemVoice = "cmn-cn-x-ccc-local")
        assertEquals(VoiceStyle("cmn-cn-x-ssa-local"), RoleVoices.dialogue(context(TtsEngineType.SYSTEM, chosen, voices = voices)))
        assertEquals(
            VoiceStyle("cmn-cn-x-ccc-local", RoleVoices.DIALOGUE_PITCH),
            RoleVoices.dialogue(context(TtsEngineType.SYSTEM, chosen, voices = voices.take(2))),
        )
        assertEquals("cmn-cn-x-ssa-local", RoleVoices.dialogue(context(TtsEngineType.SYSTEM, picks(TtsEngineType.SYSTEM, "cmn-cn-x-ssa-local"), voices = voices))?.voice)
    }

    @Test
    fun `openai voices only for a narrator from the same list`() {
        assertEquals("onyx", RoleVoices.dialogue(context(TtsEngineType.OPENAI))?.voice)
        assertEquals("nova", RoleVoices.dialogue(context(TtsEngineType.OPENAI, TtsSettings(openAiVoice = "onyx")))?.voice)
        val custom = TtsSettings(openAiVoice = "my-voice")
        assertEquals(VoiceStyle("my-voice", RoleVoices.DIALOGUE_PITCH), RoleVoices.dialogue(context(TtsEngineType.OPENAI, custom)))
        assertNull(RoleVoices.dialogue(context(TtsEngineType.OPENAI, custom.copy(openAiModel = "tts-1"))))
    }

    @Test
    fun `a style keeps speed and stays in the pitch range`() {
        val params = SpeechParams("a", 1.5f, 1.9f, "zh")
        assertEquals(SpeechParams("b", 1.5f, 2f, "zh"), VoiceStyle("b", 1.15f).applyTo(params))
    }
}
