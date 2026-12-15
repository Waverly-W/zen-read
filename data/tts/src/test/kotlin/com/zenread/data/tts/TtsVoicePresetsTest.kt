package com.zenread.data.tts

import com.zenread.data.tts.offline.OfflineVoicePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsVoicePresetsTest {
    @Test
    fun `every preset is selected after applying it`() {
        TtsVoicePresets.all.forEach { preset ->
            val settings = TtsVoicePresets.apply(TtsSettings(), preset)
            assertEquals(preset.key, preset, TtsVoicePresets.selected(settings))
        }
    }

    @Test
    fun `online voices keep auto mode, local voices are picked by hand`() {
        val online = TtsVoicePresets.apply(TtsSettings(autoEngine = false, engine = TtsEngineType.SYSTEM), TtsVoicePresets.YUNXI)
        assertTrue(online.autoEngine)
        assertEquals("zh-CN-YunxiNeural", online.edgeVoice)

        val offline = TtsVoicePresets.apply(TtsSettings(), TtsVoicePresets.XIAOYA)
        assertFalse(offline.autoEngine)
        assertEquals(TtsEngineType.OFFLINE, offline.engine)
        assertEquals(OfflineVoicePacks.PIPER_XIAOYA.voiceId(0), offline.offlineVoice)

        val system = TtsVoicePresets.apply(TtsSettings(systemVoice = "x", systemEngine = "pkg"), TtsVoicePresets.SYSTEM)
        assertEquals(TtsEngineType.SYSTEM, system.engine)
        assertEquals("x", system.systemVoice)
        assertEquals("pkg", system.systemEngine)
    }

    @Test
    fun `choosing a voice keeps the other engines' voices`() {
        val before = TtsSettings(offlineVoice = OfflineVoicePacks.KOKORO_ZH.voiceId(10))
        val after = TtsVoicePresets.apply(before, TtsVoicePresets.YUNYANG)
        assertEquals(before.offlineVoice, after.offlineVoice)
    }

    @Test
    fun `voices from the advanced options are not presets`() {
        assertNull(TtsVoicePresets.selected(TtsSettings(edgeVoice = "zh-CN-liaoning-XiaobeiNeural")))
        assertNull(TtsVoicePresets.selected(TtsSettings(autoEngine = false, engine = TtsEngineType.OPENAI)))
        assertNull(
            TtsVoicePresets.selected(
                TtsSettings(autoEngine = false, engine = TtsEngineType.OFFLINE, offlineVoice = OfflineVoicePacks.KOKORO_ZH.voiceId(10)),
            ),
        )
    }

    @Test
    fun `the default settings pick Xiaoxiao`() {
        assertEquals(TtsVoicePresets.XIAOXIAO, TtsVoicePresets.selected(TtsSettings()))
    }

    @Test
    fun `presets have unique keys and the Kokoro male voice is male`() {
        assertEquals(TtsVoicePresets.all.size, TtsVoicePresets.all.map { it.key }.toSet().size)
        assertEquals(false, TtsVoicePresets.KOKORO_MALE.female)
        assertEquals(true, TtsVoicePresets.KOKORO_FEMALE.female)
    }
}
