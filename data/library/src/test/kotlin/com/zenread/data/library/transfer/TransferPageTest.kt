package com.zenread.data.library.transfer

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferPageTest {
    private val template = File("src/main/assets/${TransferPage.ASSET_PATH}").readText()

    @Test
    fun fillsPlaceholders() {
        val page = TransferPage.render(template, maxBytes = 1234, extensions = listOf("epub", "txt")).decodeToString()
        assertTrue(page.contains("var MAX_BYTES = 1234;"))
        assertTrue(page.contains("var EXTENSIONS = [\"epub\",\"txt\"];"))
        assertFalse(page.contains("{{"))
    }

    @Test
    fun pageIsSelfContained() {
        val page = TransferPage.render(template).decodeToString()
        // No CDN or other external resource: nothing loaded by URL.
        assertFalse(Regex("""(src|href)\s*=\s*["']?(https?:)?//""", RegexOption.IGNORE_CASE).containsMatchIn(page))
        assertFalse(page.contains("@import"))
        assertFalse(page.contains("innerHTML"))
        assertTrue(page.contains("X-File-Name"))
    }
}
