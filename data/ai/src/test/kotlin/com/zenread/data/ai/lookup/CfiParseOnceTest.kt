package com.zenread.data.ai.lookup

import org.junit.Assert.assertEquals
import org.junit.Test

/** The parse-once comparisons give the same answers as comparing the strings. */
class CfiParseOnceTest {
    private val cfis = listOf(
        "epubcfi(/6/4!/4/2/1:10)",
        "epubcfi(/6/14!/4/2/1:10)",
        "epubcfi(/6/14!/4/2/1:3)",
        "epubcfi(/6/14[chap07]!/4/2,/1:0,/9:120)",
        "epubcfi(/6/14[chap07]!/4/1:999)",
        "epubcfi(/6/14)",
        "epubcfi(/6/8!/4/2)",
        "epubcfi(/6/10!/4/2)",
        "epubcfi(/6/2[a^,b^]c]!/4/2/1:5)",
        "epubcfi(/6/16!/4/2/1:0)",
        "chapter-3",
        "epubcfi(/6/2,/1:0)",
        "",
    )

    @Test
    fun `compare and isBefore with a parsed boundary match the string forms`() {
        for (a in cfis) {
            for (b in cfis) {
                val path = CfiOrder.parse(b) ?: continue
                assertEquals("$a vs $b", CfiOrder.compare(a, b), CfiOrder.compare(a, path))
                assertEquals("$a vs $b", CfiOrder.isBefore(a, b), CfiOrder.isBefore(a, path))
            }
        }
    }

    @Test
    fun `spoiler guard keeps the same items with the boundary parsed once`() {
        for (boundary in cfis) {
            val expected = cfis.filter { CfiOrder.isBefore(it, boundary) }
            assertEquals(boundary, expected, SpoilerGuard.before(cfis, boundary) { it })
            val chunks = cfis.indices.toList()
            val expectedChunks = chunks.filter { i ->
                val next = cfis.getOrNull(i + 1) ?: return@filter false
                (CfiOrder.compare(next, boundary) ?: return@filter false) <= 0
            }
            assertEquals(boundary, expectedChunks, SpoilerGuard.chunksBefore(chunks, boundary) { cfis.getOrNull(it + 1) })
        }
    }

    @Test
    fun `glossary choice matches comparing the strings`() {
        val saved = cfis.mapIndexed { i, cfi -> SavedGlossary(1, cfi, i / 20f, emptyList(), createdAt = (i * 7 % 5).toLong()) } +
            SavedGlossary(1, "epubcfi(/6/14!/4/2/1:10)", 0.9f, emptyList(), createdAt = 99)
        for (position in cfis) {
            val usable = saved.filter { (CfiOrder.compare(it.boundaryCfi, position) ?: return@filter false) <= 0 }
            val expected = usable.maxWithOrNull { a, b ->
                CfiOrder.compare(a.boundaryCfi, b.boundaryCfi)?.takeIf { it != 0 } ?: a.createdAt.compareTo(b.createdAt)
            }
            assertEquals(position, expected, GlossaryCache.choose(saved, position, 0.5f)?.glossary)
        }
    }
}
