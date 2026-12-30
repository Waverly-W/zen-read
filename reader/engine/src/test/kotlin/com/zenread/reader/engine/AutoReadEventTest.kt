package com.zenread.reader.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoReadEventTest {
    private fun args(json: String): JsonArray = Json.parseToJsonElement(json).jsonArray

    @Test
    fun `parses the end of auto scrolling`() {
        assertEquals(
            ReaderEvent.AutoScrollStopped(ReaderEvent.AutoScrollStopped.END, 3),
            ReaderEvent.parse("onAutoScrollStopped", args("""[{"reason":"end","session":3}]""")),
        )
        assertEquals(
            ReaderEvent.AutoScrollStopped("manual", null),
            ReaderEvent.parse("onAutoScrollStopped", args("""[{"reason":"manual"}]""")),
        )
        assertNull(ReaderEvent.parse("onAutoScrollStopped", args("[{}]")))
    }

    @Test
    fun `parses what a page shows`() {
        assertEquals(PageContent("字", 2), PageContent.parse(Json.parseToJsonElement("""{"text":"字","images":2}""")))
        assertEquals(PageContent("", 0, fixedLayout = true), PageContent.parse(Json.parseToJsonElement("""{"fixed":true}""")))
        assertNull(PageContent.parse(null))
    }
}
