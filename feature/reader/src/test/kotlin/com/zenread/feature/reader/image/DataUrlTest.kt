package com.zenread.feature.reader.image

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DataUrlTest {
    private val bytes = byteArrayOf(1, 2, 3, 4)
    private val base64 = Base64.getEncoder().encodeToString(bytes)

    @Test
    fun `decodes base64 images`() {
        val url = DataUrl.parse("data:image/JPEG;base64,$base64")!!
        assertEquals("image/jpeg", url.mimeType)
        assertEquals("jpg", url.extension)
        assertArrayEquals(bytes, url.bytes)
    }

    @Test
    fun `derives extensions from the subtype`() {
        assertEquals("png", DataUrl.parse("data:image/png;base64,$base64")!!.extension)
        assertEquals("svg", DataUrl.parse("data:image/svg+xml;base64,$base64")!!.extension)
        assertEquals("webp", DataUrl.parse("data:image/webp;charset=binary;base64,$base64")!!.extension)
    }

    @Test
    fun `rejects other urls`() {
        assertNull(DataUrl.parse("data:text/plain;base64,$base64"))
        assertNull(DataUrl.parse("data:image/png,raw"))
        assertNull(DataUrl.parse("data:image/png;base64,"))
        assertNull(DataUrl.parse("data:image/png;base64,%%%"))
        assertNull(DataUrl.parse("blob:https://x/1"))
    }
}
