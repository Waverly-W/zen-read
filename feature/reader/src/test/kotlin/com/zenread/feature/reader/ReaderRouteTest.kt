package com.zenread.feature.reader

import com.zenread.core.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderRouteTest {
    @Test
    fun cbzOpensInTheComicReaderUnlessLegacyIsOn() {
        assertEquals(ReaderKind.COMIC, readerKindFor(BookFormat.CBZ, useLegacyComicReader = false))
        assertEquals(ReaderKind.WEBVIEW, readerKindFor(BookFormat.CBZ, useLegacyComicReader = true))
    }

    @Test
    fun otherFormatsAndMissingBooksUseTheWebViewReader() {
        for (format in BookFormat.entries - BookFormat.CBZ) {
            assertEquals(ReaderKind.WEBVIEW, readerKindFor(format, useLegacyComicReader = false))
            assertEquals(ReaderKind.WEBVIEW, readerKindFor(format, useLegacyComicReader = true))
        }
        // The WebView reader shows "book missing".
        assertEquals(ReaderKind.WEBVIEW, readerKindFor(null, useLegacyComicReader = false))
    }
}
