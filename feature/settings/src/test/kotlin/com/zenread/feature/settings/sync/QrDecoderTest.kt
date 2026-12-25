package com.zenread.feature.settings.sync

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reads the QR code exactly as the web client draws it (`web/test/fixtures/pairing/v1.json`). */
class QrDecoderTest {
    private val fixture = Json.parseToJsonElement(File("../../web/test/fixtures/pairing/v1.json").readText()).jsonObject
    private val rows = fixture.getValue("qr").jsonArray.map { it.jsonPrimitive.content }
    private val text = fixture.getValue("code").jsonPrimitive.content

    /** A dim, unevenly lit camera image with the code turned by [turns] quarters and padded rows. */
    private fun image(turns: Int, scale: Int): ByteArray {
        val luma = ByteArray(STRIDE * HEIGHT) { index -> (90 + index % STRIDE / 16).toByte() }
        val side = rows.size * scale
        for (y in 0 until side) for (x in 0 until side) {
            var row = y / scale
            var column = x / scale
            repeat(turns) { row = column.also { column = rows.size - 1 - row } }
            luma[(y + 40) * STRIDE + x + 200] = if (rows[row][column] == '#') 40 else (170 + x / 16).toByte()
        }
        return luma
    }

    @Test
    fun readsTheCodeFromAnySide() {
        val decoder = QrDecoder()
        assertNull(decoder.decode(ByteArray(STRIDE * HEIGHT) { 120 }, STRIDE, WIDTH, HEIGHT))
        for (turns in 0..3) for (scale in listOf(4, 9)) assertEquals("$turns/$scale", text, decoder.decode(image(turns, scale), STRIDE, WIDTH, HEIGHT))
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val STRIDE = 1344
    }
}
