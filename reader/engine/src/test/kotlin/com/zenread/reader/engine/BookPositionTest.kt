package com.zenread.reader.engine

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookPositionTest {
    private fun parse(json: String) = BookPosition.parse(Json.parseToJsonElement(json))

    @Test
    fun parsesThePosition() {
        val position = parse("""{"index":3,"sectionBytes":12000,"sectionLeft":4000.5,"totalLeft":90000,"totalBytes":150000}""")!!
        assertEquals(BookPosition(3, 12000.0, 4000.5, 90000.0, 150000.0), position)
        assertEquals(60000.0, position.offset, 0.0)
    }

    @Test
    fun rejectsMalformedPositions() {
        assertNull(BookPosition.parse(null))
        assertNull(parse("null"))
        assertNull(parse("""{"index":-1,"sectionBytes":1,"sectionLeft":1,"totalLeft":1,"totalBytes":10}"""))
        assertNull(parse("""{"index":0,"sectionBytes":1,"sectionLeft":1,"totalLeft":1,"totalBytes":0}"""))
        assertNull(parse("""{"index":0,"sectionBytes":"1","sectionLeft":1,"totalLeft":1,"totalBytes":10}"""))
        assertNull(parse("""{"index":0,"sectionBytes":1,"sectionLeft":1,"totalLeft":20,"totalBytes":10}"""))
        assertNull(parse("""{"index":0,"sectionBytes":1,"sectionLeft":5,"totalLeft":2,"totalBytes":10}"""))
    }
}
