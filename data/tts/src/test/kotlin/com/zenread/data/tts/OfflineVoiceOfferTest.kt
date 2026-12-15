package com.zenread.data.tts

import com.zenread.data.tts.TtsEngineType.EDGE
import com.zenread.data.tts.TtsEngineType.OFFLINE
import com.zenread.data.tts.TtsEngineType.OPENAI
import com.zenread.data.tts.TtsEngineType.SYSTEM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineVoiceOfferTest {
    @Test
    fun `offered only after a fallback and while no offline voice is installed`() {
        assertTrue(OfflineVoiceOffer.shouldOffer(OfflineOfferStatus.DUE, offlineVoiceInstalled = false))
        assertFalse(OfflineVoiceOffer.shouldOffer(OfflineOfferStatus.DUE, offlineVoiceInstalled = true))
        assertFalse(OfflineVoiceOffer.shouldOffer(OfflineOfferStatus.NONE, offlineVoiceInstalled = false))
        assertFalse(OfflineVoiceOffer.shouldOffer(OfflineOfferStatus.DONE, offlineVoiceInstalled = false))
    }

    @Test
    fun `a downloaded voice goes before the system engine`() {
        assertEquals(listOf(EDGE, OFFLINE, SYSTEM), AutoEngineOrder.withOfflineVoice(listOf(EDGE, SYSTEM)))
        assertEquals(listOf(OFFLINE, SYSTEM, EDGE), AutoEngineOrder.withOfflineVoice(listOf(SYSTEM, EDGE)))
    }

    @Test
    fun `candidates that have it or are hand-picked are left alone`() {
        assertEquals(listOf(EDGE, OFFLINE, SYSTEM), AutoEngineOrder.withOfflineVoice(listOf(EDGE, OFFLINE, SYSTEM)))
        assertEquals(listOf(OPENAI), AutoEngineOrder.withOfflineVoice(listOf(OPENAI)))
        assertEquals(emptyList<TtsEngineType>(), AutoEngineOrder.withOfflineVoice(emptyList()))
    }

    @Test
    fun `the suggested voice is the small one`() {
        assertTrue(OfflineVoiceOffer.PACK.downloadBytes < 20_000_000)
    }
}
