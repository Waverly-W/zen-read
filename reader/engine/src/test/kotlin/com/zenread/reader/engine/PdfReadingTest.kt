package com.zenread.reader.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** The answers foliate-js gets; what it does with them is in `src/test/js/pdf-trim.mjs`. */
class PdfReadingTest {
    @Test
    fun wholePagesUnlessTrimmed() {
        assertEquals("""{"enabled":false,"layout":{"version":1,"pages":{}}}""", PdfReading.settings(false).toString())
        assertEquals(
            """{"enabled":true,"layout":{"version":1,"all":{"autoCrop":true,"autoMargin":0.015},"pages":{}}}""",
            PdfReading.settings(true).toString(),
        )
    }
}
