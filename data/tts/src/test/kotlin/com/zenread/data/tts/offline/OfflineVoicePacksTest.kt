package com.zenread.data.tts.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineVoicePacksTest {
    @Test
    fun kokoroSpeakersMatchTheModelOrder() {
        val speakers = OfflineVoicePacks.KOKORO_ZH.speakers
        assertEquals(103, speakers.size)
        assertEquals((0 until 103).toList(), speakers.map { it.sid })
        assertEquals("zf_001", speakers[3].name)
        assertEquals("zf_099", speakers[57].name)
        assertEquals("zm_009", speakers[58].name)
        assertEquals("zm_100", speakers[102].name)
        assertEquals(55, speakers.count { it.name.startsWith("zf_") })
        assertEquals(45, speakers.count { it.name.startsWith("zm_") })
    }

    @Test
    fun voiceIdsRoundTrip() {
        OfflineVoicePacks.all.forEach { pack ->
            val (parsed, sid) = OfflineVoicePacks.parseVoice(pack.voiceId(pack.defaultSid))!!
            assertEquals(pack, parsed)
            assertEquals(pack.defaultSid, sid)
        }
        assertNull(OfflineVoicePacks.parseVoice("kokoro-zh-v1_1-int8/999"))
        assertNull(OfflineVoicePacks.parseVoice("unknown/1"))
        assertNull(OfflineVoicePacks.parseVoice("garbage"))
    }

    @Test
    fun packsArePinned() {
        OfflineVoicePacks.all.forEach { pack ->
            assertTrue(pack.id, Regex("^[0-9a-f]{64}$").matches(pack.sha256))
            assertTrue(pack.id, pack.url.startsWith("https://"))
            assertEquals(pack.id, OfflineVoicePacks.all.count { it.id == pack.id }, 1)
        }
    }
}
