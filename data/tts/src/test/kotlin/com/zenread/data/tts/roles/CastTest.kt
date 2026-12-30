package com.zenread.data.tts.roles

import com.zenread.data.tts.BookScript
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineVoicePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastTest {
    private val f = SpeakerGender.FEMALE
    private val m = SpeakerGender.MALE
    private val u = SpeakerGender.UNKNOWN

    @Test
    fun `members keep their place and gender`() {
        val first = CastBook.merge(emptyList(), listOf(Speaker("甲", m), Speaker("乙", f), Speaker("丙", m), Speaker("丁", u)), 8)
        assertEquals(listOf(0, 0, 1, -1), first.map { it.ordinal })
        val second = CastBook.merge(first, listOf(Speaker("戊", f), Speaker("丁", f), Speaker("甲", f)), 6)
        assertEquals(first.take(3).map { it.gender to it.ordinal }, second.take(3).map { it.gender to it.ordinal })
        assertEquals(CastMember("丁", f, 2, 6), second[3])
        assertEquals(CastMember("戊", f, 1, 6), second[4])
        assertEquals(6, second[0].firstSection)
    }

    @Test
    fun `nobody from later on is sent or shown`() {
        val members = listOf(CastMember("甲", m, 0, 4, heard = true), CastMember("乙", f, 0, 8, heard = true), CastMember("丙", m, 1, 4))
        assertEquals(listOf("甲", "丙"), CastBook.known(members, 6).map { it.name })
        assertEquals(listOf("甲"), CastBook.shown(members, 6).map { it.name })
        assertEquals(listOf("甲", "乙"), CastBook.shown(members, 8).map { it.name })
    }

    @Test
    fun `non-names are dropped`() {
        assertEquals("张三", CastBook.cleanName(" 张三 "))
        for (name in listOf(null, "", " ", "Unknown", "旁白")) assertNull(CastBook.cleanName(name))
    }

    // --- Voices ---

    private fun edge(script: BookScript = BookScript.CHINESE) = VoiceContext(TtsEngineType.EDGE, TtsSettings(), script, RoleVoices.edgeVoices)

    private fun style(context: VoiceContext, gender: SpeakerGender, ordinal: Int, picked: String? = null) =
        RoleVoices.character(context, CastMember("x", gender, ordinal, 0), picked)

    @Test
    fun `characters get different voices of their gender`() {
        val context = edge()
        val women = (0..5).map { style(context, f, it) }
        val men = (0..5).map { style(context, m, it) }
        assertEquals(12, (women + men).toSet().size)
        assertFalse((women + men).any { it?.voice == context.narrator })
        assertEquals("zh-CN-XiaoyiNeural", women[0]?.voice)
        assertEquals("zh-CN-YunxiNeural", men[0]?.voice)
        assertEquals(women[0], style(context, f, 0))
    }

    @Test
    fun `a picked voice wins while the engine has it`() {
        assertEquals("zh-CN-YunjianNeural", style(edge(), f, 0, "zh-CN-YunjianNeural")?.voice)
        assertEquals("zh-CN-XiaoyiNeural", style(edge(), f, 0, "gone")?.voice)
        // Also for someone whose gender is unknown, who otherwise has no voice of their own.
        assertNull(style(edge(), u, -1))
        assertEquals("zh-CN-YunjianNeural", style(edge(), u, -1, "zh-CN-YunjianNeural")?.voice)
    }

    @Test
    fun `one voice plays everyone by pitch or not at all`() {
        val system = VoiceContext(TtsEngineType.SYSTEM, TtsSettings(), null, emptyList())
        assertNotEquals(style(system, f, 0), style(system, m, 0))
        val xiaoya = OfflineVoicePacks.PIPER_XIAOYA.let { TtsVoice(it.voiceId(0), "Xiaoya", "zh-CN", "Female") }
        val piper = VoiceContext(TtsEngineType.OFFLINE, TtsSettings(), null, listOf(xiaoya))
        assertFalse(RoleVoices.supportsCast(piper))
        assertNull(style(piper, m, 0))
    }

    @Test
    fun `voices without a gender are dealt out`() {
        val voices = listOf("a", "b", "c", "d", "n").map { TtsVoice(it, it, "zh-CN") }
        val context = VoiceContext(TtsEngineType.SYSTEM, TtsSettings(systemVoice = "n"), null, voices)
        assertEquals(listOf("a", "c", "b", "d"), listOf(style(context, f, 0), style(context, f, 1), style(context, m, 0), style(context, m, 1)).map { it?.voice })
    }
}
