package com.zenread.data.tts.offline

import org.junit.Assert.assertEquals
import org.junit.Test

class ChunkCallbackTest {
    @Test
    fun hasTheMethodSherpaLooksUpOverJni() {
        // sherpa-onnx calls GetMethodID(cls, "invoke", "([F)Ljava/lang/Integer;"); a lambda or
        // fun interface would only have invoke(Object) and abort the process.
        val method = ChunkCallback::class.java.getMethod("invoke", FloatArray::class.java)
        assertEquals(Integer::class.java, method.returnType)
    }

    @Test
    fun returnsZeroToStopGeneration() {
        assertEquals(1, ChunkCallback { true }(floatArrayOf(0f)))
        assertEquals(0, ChunkCallback { false }(floatArrayOf(0f)))
    }
}
