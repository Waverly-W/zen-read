package com.zenread.reader.comic

import com.zenread.reader.comic.TestVectors.strings
import org.junit.Assert.assertEquals
import org.junit.Test

/** [ZipJsCp437] against zip.js's own table (`zipjs-cp437.json`, read back by comic-vectors.mjs). */
class ZipJsCp437Test {
    private val table = TestVectors.load("zipjs-cp437.json").getValue("table").strings()

    @Test
    fun everyByteMatchesZipJs() {
        assertEquals(256, table.size)
        for (b in 0..255) {
            assertEquals("byte 0x%02X".format(b), table[b], ZipJsCp437.decode(byteArrayOf(b.toByte())))
        }
    }

    @Test
    fun decodesByteByByte() {
        // 第 in GBK is B5 DA; zip.js shows it as ╡┌.
        assertEquals("╡┌1.jpg", ZipJsCp437.decode(byteArrayOf(0xB5.toByte(), 0xDA.toByte()) + "1.jpg".toByteArray()))
    }
}
