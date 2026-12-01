package com.zenread.data.ai.highlights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightRetrievalLogicTest {
    private fun doc(id: Long, text: String = "text $id", note: String? = null, color: String = "F6C945", bookId: Long = 1) = HighlightDoc(
        annotationId = id,
        bookId = bookId,
        bookTitle = "Book $bookId",
        bookAuthor = "",
        chapter = "Ch",
        cfi = "epubcfi(/6/$id)",
        text = text,
        note = note,
        color = color,
        position = id / 100f,
        createdAt = id,
    )

    private fun hit(id: Long, bookId: Long, createdAt: Long, text: String = "t") = HighlightHit(
        annotationId = id, bookId = bookId, bookTitle = "B$bookId", bookAuthor = "", chapter = "", cfi = "c$id",
        text = text, note = null, color = "F6C945", createdAt = createdAt,
    )

    @Test
    fun `diff upserts new and changed rows and deletes missing ones`() {
        val a = doc(1)
        val b = doc(2)
        val c = doc(3)
        val existing = mapOf(1L to a.signature, 2L to "stale", 9L to "gone")
        val diff = IndexDiff.of(existing, listOf(a, b, c))
        assertEquals(setOf(2L, 3L), diff.upserts.map { it.annotationId }.toSet())
        assertEquals(listOf(9L), diff.deletes)
        assertTrue(IndexDiff.of(mapOf(1L to a.signature), listOf(a)).isEmpty)
    }

    @Test
    fun `color change keeps the content hash but a note change does not`() {
        val base = doc(1, note = "mine")
        val recolored = base.copy(color = "62B0F0")
        val renoted = base.copy(note = "changed")
        assertNotEquals(base.signature, recolored.signature)
        assertEquals(base.contentHash, recolored.contentHash)
        assertNotEquals(base.contentHash, renoted.contentHash)
        assertEquals("text 1\nmine", base.body)
    }

    @Test
    fun `filter clause binds books colors and tags in order`() {
        val clause = HighlightSql.filterClause(HighlightFilter(bookIds = setOf(3, 1), colors = setOf("f6c945"), tags = setOf("习惯")))
        assertEquals(
            " AND h.bookId IN (?,?) AND upper(h.color) IN (?) AND (instr(h.tags, ?) > 0)",
            clause.sql,
        )
        assertEquals(listOf<Any>(1L, 3L, "F6C945", TagCodec.needle("习惯")), clause.args)
        assertEquals(SqlClause("", emptyList()), HighlightSql.filterClause(HighlightFilter.NONE))
        assertEquals(" AND 0", HighlightSql.filterClause(HighlightFilter(bookIds = emptySet())).sql)
    }

    @Test
    fun `filter matches in memory like the sql`() {
        val filter = HighlightFilter(bookIds = setOf(1), colors = setOf("f6c945"))
        assertTrue(filter.matches(1, "F6C945", emptyList()))
        assertFalse(filter.matches(2, "F6C945", emptyList()))
        assertFalse(filter.matches(1, "62B0F0", emptyList()))
        assertTrue(HighlightFilter(tags = setOf("a")).matches(5, "x", listOf("b", "a")))
        assertFalse(HighlightFilter(tags = setOf("a")).matches(5, "x", emptyList()))
    }

    @Test
    fun `tags round trip and match whole tags only`() {
        val encoded = TagCodec.encode(listOf("work", "habit"))
        assertEquals(listOf("work", "habit"), TagCodec.decode(encoded))
        assertTrue(encoded.contains(TagCodec.needle("habit")))
        assertFalse(encoded.contains(TagCodec.needle("hab")))
        assertEquals("", TagCodec.encode(emptyList()))
    }

    @Test
    fun `keywords drop request words and keep the topic`() {
        assertEquals("习惯的", HighlightQuery.keywords("我划过哪些关于习惯的内容"))
        assertEquals("对拖延的", HighlightQuery.keywords("这几本书对拖延的看法有什么不同"))
        assertEquals("habits", HighlightQuery.keywords("What did I highlight about habits?"))
        // Nothing left: keep the question.
        assertEquals("整理笔记", HighlightQuery.keywords("整理笔记"))
        assertEquals("highlights", HighlightQuery.keywords("highlights"))
    }

    @Test
    fun `short follow ups borrow the previous question`() {
        assertEquals("关于习惯的划线\n那第二本呢？", HighlightQuery.retrievalQuery("那第二本呢？", listOf("关于习惯的划线")))
        assertEquals("拖延症怎么克服", HighlightQuery.retrievalQuery("拖延症怎么克服", listOf("关于习惯的划线")))
        assertEquals("嗯？", HighlightQuery.retrievalQuery("嗯？", emptyList()))
    }

    @Test
    fun `whole pool fits by count and characters`() {
        val hits = (1L..3L).map { hit(it, 1, it, text = "x".repeat(10)) }
        assertTrue(HighlightSelection.fitsWhole(hits, maxCount = 3, maxChars = 30))
        assertFalse(HighlightSelection.fitsWhole(hits, maxCount = 2, maxChars = 30))
        assertFalse(HighlightSelection.fitsWhole(hits, maxCount = 3, maxChars = 29))
    }

    @Test
    fun `book order groups books by latest highlight then reading position`() {
        val hits = listOf(hit(1, bookId = 1, createdAt = 10), hit(2, bookId = 2, createdAt = 50), hit(3, bookId = 1, createdAt = 20), hit(4, bookId = 2, createdAt = 5))
        val positions = mapOf(1L to 0.9f, 3L to 0.1f, 2L to 0.5f, 4L to 0.2f)
        assertEquals(listOf(4L, 2L, 3L, 1L), HighlightSelection.bookOrder(hits, positions).map { it.annotationId })
    }
}
