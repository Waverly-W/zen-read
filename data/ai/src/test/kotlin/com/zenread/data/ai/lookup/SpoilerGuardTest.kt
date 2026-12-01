package com.zenread.data.ai.lookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoilerGuardTest {
    @Test
    fun `orders by spine step, then path, then character offset`() {
        assertTrue(CfiOrder.isBefore("epubcfi(/6/4!/4/2/1:10)", "epubcfi(/6/6!/4/2/1:0)"))
        assertTrue(CfiOrder.isBefore("epubcfi(/6/14!/4/2/1:10)", "epubcfi(/6/14!/4/4/1:0)"))
        assertTrue(CfiOrder.isBefore("epubcfi(/6/14!/4/2/1:3)", "epubcfi(/6/14!/4/2/1:10)"))
        assertFalse(CfiOrder.isBefore("epubcfi(/6/14!/4/2/1:10)", "epubcfi(/6/14!/4/2/1:10)"))
        assertFalse(CfiOrder.isBefore("epubcfi(/6/16!/4/2/1:0)", "epubcfi(/6/14!/4/2/1:10)"))
        // Numeric, not lexicographic: /10 comes after /8.
        assertTrue(CfiOrder.isBefore("epubcfi(/6/8!/4/2)", "epubcfi(/6/10!/4/2)"))
    }

    @Test
    fun `a range compares by its start and assertions are ignored`() {
        val page = "epubcfi(/6/14[chap07]!/4/2,/1:0,/9:120)"
        assertTrue(CfiOrder.isBefore("epubcfi(/6/14[chap07]!/4/1:999)", page))
        assertEquals(0, CfiOrder.compare("epubcfi(/6/14!/4/2/1:0)", page))
        assertFalse(CfiOrder.isBefore("epubcfi(/6/14!/4/2/9:5)", page))
        // Escaped brackets and commas inside an assertion do not split the range.
        assertEquals(0, CfiOrder.compare("epubcfi(/6/2[a^,b^]c]!/4/2/1:5)", "epubcfi(/6/2!/4/2/1:5)"))
        assertEquals(0, CfiOrder.compare("epubcfi(/6/2!/4[x,y]/2/1:5)", "epubcfi(/6/2!/4/2/1:5)"))
    }

    @Test
    fun `a section CFI comes before positions inside the section`() {
        assertTrue(CfiOrder.isBefore("epubcfi(/6/14)", "epubcfi(/6/14!/4/2/1:0)"))
        assertTrue(CfiOrder.isBefore("epubcfi(/6/12!/4/2/1:0)", "epubcfi(/6/14)"))
    }

    @Test
    fun `malformed CFIs fail closed`() {
        assertNull(CfiOrder.compare("chapter-3", "epubcfi(/6/2)"))
        assertNull(CfiOrder.compare("epubcfi(/6/x)", "epubcfi(/6/2)"))
        assertNull(CfiOrder.compare("epubcfi(/6/2,/1:0)", "epubcfi(/6/2)"))
        assertFalse(CfiOrder.isBefore("", "epubcfi(/6/2)"))
        assertFalse(CfiOrder.isBefore("epubcfi(/6/2)", "garbage"))
    }

    @Test
    fun `spatial offsets are not read as character offsets`() {
        assertEquals(0, CfiOrder.compare("epubcfi(/6/4[p.jpg]@0:37.5)", "epubcfi(/6/4)"))
    }

    @Test
    fun `occurrences at or after the position are dropped`() {
        val boundary = "epubcfi(/6/10!/4/6/1:20)"
        val hits = listOf(
            "epubcfi(/6/2!/4/2/1:5)",
            "epubcfi(/6/10!/4/6/1:19)",
            "epubcfi(/6/10!/4/6/1:20)", // the selection itself
            "epubcfi(/6/10!/4/8/1:0)", // later on the page
            "epubcfi(/6/30!/4/2/1:0)", // later chapter
            "not a cfi",
        )
        assertEquals(hits.take(2), SpoilerGuard.before(hits, boundary) { it })
    }

    @Test
    fun `a chunk counts only when the next chunk starts at or before the position`() {
        data class Chunk(val id: Int, val next: String?)
        val boundary = "epubcfi(/6/10!/4/6/1:20)"
        val chunks = listOf(
            Chunk(1, "epubcfi(/6/8!/4/2)"), // ends in an earlier chapter
            Chunk(2, "epubcfi(/6/10!/4/6/1:20)"), // ends exactly at the position
            Chunk(3, "epubcfi(/6/10!/4/8)"), // the reader is inside this one
            Chunk(4, "epubcfi(/6/40!/4/2)"),
            Chunk(5, null), // last chunk of the book
            Chunk(6, "broken"),
        )
        assertEquals(listOf(1, 2), SpoilerGuard.chunksBefore(chunks, boundary) { it.next }.map { it.id })
    }
}
