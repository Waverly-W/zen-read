package com.zenread.reader.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchAndImageEventTest {
    private fun args(json: String): JsonArray = Json.parseToJsonElement(json).jsonArray

    @Test
    fun `parses a chapter of search hits`() {
        val event = ReaderEvent.parse(
            "onSearch",
            args(
                """[{"label":" Chapter 2 ","requestId":3,"subitems":[
                     {"cfi":"epubcfi(/6/4!/4/2,/1:0,/1:5)","excerpt":{"pre":"…the ","match":"whale","post":" rose"}},
                     {"excerpt":{"match":"no cfi"}},
                     {"cfi":"epubcfi(/6/4!/4/8,/1:3,/1:8)"}]}]""",
            ),
        ) as ReaderEvent.SearchHits
        assertEquals(3L, event.requestId)
        assertEquals("Chapter 2", event.chapter)
        assertEquals(
            listOf(
                ReaderEvent.SearchHit("epubcfi(/6/4!/4/2,/1:0,/1:5)", "…the ", "whale", " rose"),
                ReaderEvent.SearchHit("epubcfi(/6/4!/4/8,/1:3,/1:8)", "", "", ""),
            ),
            event.hits,
        )
    }

    @Test
    fun `parses progress and failure, and needs a request id`() {
        assertEquals(
            ReaderEvent.SearchProgress(7, 0.25f),
            ReaderEvent.parse("onSearch", args("""[{"process":0.25,"requestId":7.0}]""")),
        )
        assertEquals(
            ReaderEvent.SearchProgress(7, 1f),
            ReaderEvent.parse("onSearch", args("""[{"process":1.5,"requestId":7}]""")),
        )
        assertEquals(ReaderEvent.SearchFailed(2), ReaderEvent.parse("onSearch", args("""[{"error":true,"requestId":2}]""")))
        assertNull(ReaderEvent.parse("onSearch", args("""[{"process":0.5}]""")))
        assertNull(ReaderEvent.parse("onSearch", args("""[{"process":0.5,"requestId":"7"}]""")))
        assertNull(ReaderEvent.parse("onSearch", args("""[{"process":0.5,"requestId":1.5}]""")))
    }

    @Test
    fun `parses image clicks with a data url and a token`() {
        assertEquals(
            ReaderEvent.ImageClick("data:image/png;base64,AAAA", 4),
            ReaderEvent.parse("onImageClick", args("""[{"image":"data:image/png;base64,AAAA","token":4}]""")),
        )
        assertNull(ReaderEvent.parse("onImageClick", args("""[{"image":"https://example.com/a.png","token":4}]""")))
        assertNull(ReaderEvent.parse("onImageClick", args("""[{"image":"data:image/png;base64,AAAA"}]""")))
    }
}
