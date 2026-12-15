package com.zenread.data.tts

import com.zenread.data.tts.TtsEngineType.EDGE
import com.zenread.data.tts.TtsEngineType.OFFLINE
import com.zenread.data.tts.TtsEngineType.SYSTEM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEngineOrderTest {
    @Test
    fun `online leads with Edge, then offline voices, then the system`() {
        assertEquals(listOf(EDGE, OFFLINE, SYSTEM), AutoEngineOrder.order(online = true, offlineVoiceInstalled = true))
        assertEquals(listOf(EDGE, SYSTEM), AutoEngineOrder.order(online = true, offlineVoiceInstalled = false))
    }

    @Test
    fun `offline keeps Edge as a last try`() {
        assertEquals(listOf(OFFLINE, SYSTEM, EDGE), AutoEngineOrder.order(online = false, offlineVoiceInstalled = true))
        assertEquals(listOf(SYSTEM, EDGE), AutoEngineOrder.order(online = false, offlineVoiceInstalled = false))
    }

    @Test
    fun `hand over goes down the list and skips engines given up`() {
        val candidates = listOf(EDGE, OFFLINE, SYSTEM)
        assertEquals(OFFLINE, AutoEngineOrder.next(candidates, EDGE, emptySet()))
        assertEquals(SYSTEM, AutoEngineOrder.next(candidates, EDGE, setOf(OFFLINE)))
        assertEquals(SYSTEM, AutoEngineOrder.next(candidates, OFFLINE, setOf(EDGE)))
        assertNull(AutoEngineOrder.next(candidates, SYSTEM, emptySet()))
    }

    @Test
    fun `a hand-picked engine has nowhere to go`() {
        assertNull(AutoEngineOrder.next(listOf(EDGE), EDGE, emptySet()))
    }

    @Test
    fun `an engine missing from the list hands over to the first one left`() {
        assertEquals(EDGE, AutoEngineOrder.next(listOf(EDGE, SYSTEM), OFFLINE, setOf(OFFLINE)))
    }

    @Test
    fun `only network failures are worth trying again later`() {
        assertTrue(AutoEngineOrder.transient(TtsException(TtsException.Reason.NETWORK, "")))
        TtsException.Reason.entries.filter { it != TtsException.Reason.NETWORK }.forEach {
            assertFalse(it.name, AutoEngineOrder.transient(TtsException(it, "", statusCode = 403)))
        }
    }
}
