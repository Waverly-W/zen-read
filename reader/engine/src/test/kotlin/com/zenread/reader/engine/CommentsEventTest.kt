package com.zenread.reader.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommentsEventTest {
    private fun args(json: String): JsonArray = Json.parseToJsonElement(json).jsonArray

    @Test
    fun `parses a comment bubble tap`() {
        assertEquals(
            ReaderEvent.CommentsTap("epubcfi(/6/4!/4/10)"),
            ReaderEvent.parse("onZenComments", args("""[{"cfi":"epubcfi(/6/4!/4/10)"}]""")),
        )
        assertNull(ReaderEvent.parse("onZenComments", args("""[{}]""")))
        assertNull(ReaderEvent.parse("onZenComments", args("""[]""")))
    }
}
