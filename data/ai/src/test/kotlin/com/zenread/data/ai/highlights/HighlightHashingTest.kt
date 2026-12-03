package com.zenread.data.ai.highlights

import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class HighlightHashingTest {
    /** The encoder used before: one `"%02x".format` per byte. */
    private fun formatHex(bytes: ByteArray, count: Int) = bytes.take(count).joinToString("") { "%02x".format(it) }

    @Test
    fun hexMatchesFormatForEveryByte() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(formatHex(all, all.size), HighlightHashing.hex(all))
    }

    @Test
    fun hashMatchesPreviousEncoding() {
        val random = Random(42)
        val inputs = listOf("", "a", "划线 note\n\u001Etag", "x".repeat(10_000)) +
            List(200) { String(CharArray(random.nextInt(0, 64)) { random.nextInt(0x20, 0x3000).toChar() }) }
        inputs.forEach { input ->
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            assertEquals(formatHex(digest, 16), HighlightHashing.hash(input))
        }
    }

    @Test
    fun lazyFieldsKeepDataClassSemantics() {
        val doc = HighlightDoc(1, 2, "B", "A", "C", "cfi", " text ", " note ", "F6C945", listOf("t1", "t2"), 0.5f, 10)
        assertEquals("text\nnote\nt1 t2", doc.body)
        val copy = doc.copy()
        assertNotSame(doc, copy)
        assertEquals(doc, copy)
        assertEquals(doc.hashCode(), copy.hashCode())
        assertEquals(doc.signature, copy.signature)
        assertEquals(doc.contentHash, copy.contentHash)
        val recolored = doc.copy(color = "000000")
        assertEquals(doc.contentHash, recolored.contentHash)
        assertEquals(false, doc.signature == recolored.signature)
        assertEquals(false, doc.contentHash == doc.copy(text = "other").contentHash)
    }
}
