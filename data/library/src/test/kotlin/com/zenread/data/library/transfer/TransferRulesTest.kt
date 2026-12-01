package com.zenread.data.library.transfer

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferRulesTest {
    @Test
    fun tokensAreShortRandomAndUnambiguous() {
        val tokens = (1..2000).map { TransferRules.newToken() }
        assertEquals(tokens.size, tokens.toSet().size)
        tokens.forEach { token ->
            assertEquals(TransferRules.TOKEN_LENGTH, token.length)
            assertTrue(token, token.all { it in 'a'..'z' || it in '2'..'9' })
            assertTrue(token, token.none { it in "01ilo" })
        }
    }

    @Test
    fun tokenCheck() {
        assertTrue(TransferRules.tokenMatches("abcd2345", "abcd2345"))
        assertFalse(TransferRules.tokenMatches("abcd2345", "abcd2346"))
        assertFalse(TransferRules.tokenMatches("abcd2345", "abcd234"))
        assertFalse(TransferRules.tokenMatches("abcd2345", "ABCD2345"))
        assertFalse(TransferRules.tokenMatches("abcd2345", ""))
        assertFalse(TransferRules.tokenMatches("abcd2345", null))
    }

    @Test
    fun splitsPaths() {
        assertEquals("tok" to "", TransferRules.splitPath("/tok"))
        assertEquals("tok" to "/", TransferRules.splitPath("/tok/"))
        assertEquals("tok" to "/upload", TransferRules.splitPath("/tok/upload"))
        assertEquals("" to "", TransferRules.splitPath("/"))
        assertNull(TransferRules.splitPath("tok/upload"))
    }

    @Test
    fun supportsWhatTheImporterSupports() {
        listOf("a.epub", "B.EPUB", "c.mobi", "d.azw3", "e.azw", "f.fb2", "g.fbz", "h.pdf", "i.cbz", "j.txt", "k.TXT", "l.cbr", "m.CB7", "n.cbt")
            .forEach { assertTrue(it, TransferRules.isSupported(it)) }
        listOf("a.exe", "b.zip", "c", "d.epub.exe", ".txt.", "e.html")
            .forEach { assertFalse(it, TransferRules.isSupported(it)) }
        assertTrue("txt" in TransferRules.extensions)
        assertTrue("epub" in TransferRules.extensions)
        assertTrue("cbr" in TransferRules.extensions)
    }

    @Test
    fun sanitizesFileNames() {
        assertEquals("三体.txt", TransferRules.sanitizeFileName("三体.txt"))
        assertEquals("evil.epub", TransferRules.sanitizeFileName("../../evil.epub"))
        assertEquals("evil.epub", TransferRules.sanitizeFileName("C:\\Users\\me\\evil.epub"))
        assertEquals("a_b_.pdf", TransferRules.sanitizeFileName("a<b>.pdf"))
        assertEquals("ab.epub", TransferRules.sanitizeFileName("a\u0000\u0007b.epub"))
        assertEquals("booktxt.exe", TransferRules.sanitizeFileName("book\u202Etxt.exe"))
        assertEquals("hidden.epub", TransferRules.sanitizeFileName("...hidden.epub"))
        assertEquals("trailing.epub", TransferRules.sanitizeFileName("  trailing.epub . "))
        assertEquals("book", TransferRules.sanitizeFileName(".."))
        assertEquals("book", TransferRules.sanitizeFileName("/"))
        assertEquals("book", TransferRules.sanitizeFileName(""))
    }

    @Test
    fun longNamesKeepTheirExtension() {
        val name = TransferRules.sanitizeFileName("长".repeat(300) + ".epub")
        assertEquals(120, name.length)
        assertTrue(name.endsWith(".epub"))
        // A surrogate pair at the cut is dropped whole.
        val emoji = TransferRules.sanitizeFileName("a".repeat(115) + "\uD83D\uDCDA\uD83D\uDCDA" + ".txt")
        assertTrue(emoji.endsWith(".txt"))
        assertFalse(emoji.dropLast(4).last().isHighSurrogate())
    }

    @Test
    fun sanitizedNamesStayInsideTheirDirectory() {
        val dir = File("/tmp/transfer-test")
        listOf("../x.epub", "..\\..\\x.epub", "/etc/passwd", "a/../../b.txt", "..", ".", "~/.bashrc").forEach { raw ->
            val file = File(dir, TransferRules.sanitizeFileName(raw))
            assertEquals(raw, dir.canonicalPath, file.canonicalFile.parentFile!!.path)
        }
    }
}
