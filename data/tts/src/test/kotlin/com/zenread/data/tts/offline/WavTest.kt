package com.zenread.data.tts.offline

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class WavTest {
    @Test
    fun writesAPcm16MonoHeaderAndClampsSamples() {
        val wav = Wav.encode(floatArrayOf(0f, 1f, -1f, 2f), sampleRate = 24_000)
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(44 + 8, wav.size)
        assertEquals(36 + 8, buf.getInt(4))
        assertEquals(1, buf.getShort(22).toInt()) // mono
        assertEquals(24_000, buf.getInt(24))
        assertEquals(16, buf.getShort(34).toInt())
        assertEquals(8, buf.getInt(40))
        assertEquals(0, buf.getShort(44).toInt())
        assertEquals(Short.MAX_VALUE, buf.getShort(46))
        assertEquals((-Short.MAX_VALUE).toShort(), buf.getShort(48))
        assertEquals(Short.MAX_VALUE, buf.getShort(50)) // 2f clamped
    }
}
