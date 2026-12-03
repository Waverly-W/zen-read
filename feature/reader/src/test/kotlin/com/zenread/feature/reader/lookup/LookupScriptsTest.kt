package com.zenread.feature.reader.lookup

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupScriptsTest {
    @Test
    fun `scripts do not test ranges with instanceof, which fails across the section iframe`() {
        val boundary = "epubcfi(/6/2!/4/2,/1:0,/1:1)"
        listOf(
            LookupScripts.paragraph(boundary),
            LookupScripts.occurrences("x", boundary),
            LookupScripts.sampledTextBefore(boundary, 30_000),
        ).forEach { assertFalse(it, it.contains("instanceof Range")) }
    }

    private val boundary = "epubcfi(/6/10!/4/6/1:20)"

    @Test
    fun `hits from the page are filtered again and the count follows`() {
        val json = Json.parseToJsonElement(
            """
            {"count": 12, "hits": [
              {"cfi": "epubcfi(/6/2!/4/2/1:5)", "chapter": " One ", "pre": "met ", "match": "Ann", "post": " today"},
              {"cfi": "epubcfi(/6/10!/4/6/1:19)", "chapter": "Five", "pre": "", "match": "Ann", "post": ""},
              {"cfi": "epubcfi(/6/12!/4/2/1:0)", "chapter": "Six", "pre": "", "match": "Ann", "post": ""},
              {"cfi": "", "match": "Ann"},
              "junk"
            ]}
            """.trimIndent(),
        )
        val result = LookupScripts.parseOccurrences(json, boundary)!!
        assertEquals(listOf("epubcfi(/6/2!/4/2/1:5)", "epubcfi(/6/10!/4/6/1:19)"), result.hits.map { it.cfi })
        assertEquals("One", result.hits.first().chapter)
        assertEquals("met Ann today", result.hits.first().excerpt)
        assertEquals(11, result.count)
    }

    @Test
    fun `nothing from a failed scan`() {
        assertNull(LookupScripts.parseOccurrences(null, boundary))
        assertEquals(0, LookupScripts.parseOccurrences(Json.parseToJsonElement("{}"), boundary)!!.count)
    }

    @Test
    fun `scripts embed values as JSON strings`() {
        val script = LookupScripts.occurrences("it's \"quoted\"", boundary)
        assertTrue(script.contains("\"it's \\\"quoted\\\"\""))
        assertTrue(script.contains("\"$boundary\""))
    }
}
