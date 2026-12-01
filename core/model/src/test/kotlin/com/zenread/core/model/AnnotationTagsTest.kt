package com.zenread.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationTagsTest {
    @Test
    fun normalize_trimsHashesAndCollapsesWhitespace() {
        assertEquals("金句", AnnotationTags.normalize("  #金句 "))
        assertEquals("open question", AnnotationTags.normalize("open \t  question"))
        assertNull(AnnotationTags.normalize(" # "))
        assertEquals(AnnotationTags.MAX_LENGTH, AnnotationTags.normalize("x".repeat(100))!!.length)
    }

    @Test
    fun normalizeAll_dedupesIgnoringCaseAndPrefersKnownSpelling() {
        assertEquals(
            listOf("Ideas", "人物"),
            AnnotationTags.normalizeAll(listOf("ideas", "人物", "IDEAS", " "), known = listOf("Ideas")),
        )
        assertEquals(listOf("a", "B", "c"), AnnotationTags.normalizeAll(listOf("c", "B", "a")))
    }

    @Test
    fun split_acceptsAsciiAndChineseSeparators() {
        assertEquals(listOf("a", "b", "c", "d"), AnnotationTags.split("a, b，c、d"))
    }

    @Test
    fun suggest_prefersPrefixMatchesAndSkipsSelected() {
        val known = listOf("人物", "Quotes", "to do", "questions", "Idea")
        assertEquals(listOf("Quotes", "questions"), AnnotationTags.suggest("Q", known, selected = emptyList()))
        assertEquals(listOf("to do", "Quotes", "questions"), AnnotationTags.suggest("t", known, selected = emptyList()))
        assertEquals(listOf("人物", "to do"), AnnotationTags.suggest(" ", known, selected = listOf("quotes"), limit = 2))
    }

    private fun mark(
        bookId: Long = 1,
        color: String = "F6C945",
        note: String? = null,
        tags: List<String> = emptyList(),
        type: AnnotationType = AnnotationType.HIGHLIGHT,
        text: String = "Call me Ishmael",
    ) = Annotation(1, bookId, type, "cfi", text, "", color, note, 0f, 0, 0, tags)

    @Test
    fun filter_combinesDimensionsWithAndAndValuesWithOr() {
        val filter = AnnotationFilter(bookIds = setOf(1, 2), colors = setOf("f6c945"), tags = setOf("Whale"))
        assertTrue(filter.matches(mark(tags = listOf("whale"))))
        assertTrue(filter.matches(mark(bookId = 2, tags = listOf("sea", "WHALE"))))
        assertFalse(filter.matches(mark(bookId = 3, tags = listOf("whale"))))
        assertFalse(filter.matches(mark(color = "7CCB8B", tags = listOf("whale"))))
        assertFalse(filter.matches(mark(tags = listOf("sea"))))
    }

    @Test
    fun filter_queryMatchesTextNoteTitleAndTagsIgnoringCase() {
        assertTrue(AnnotationFilter(query = "ishmael").matches(mark()))
        assertTrue(AnnotationFilter(query = "WHITE").matches(mark(note = "the white whale")))
        assertTrue(AnnotationFilter(query = "moby").matches(mark(), bookTitle = "Moby-Dick"))
        assertTrue(AnnotationFilter(query = "quot").matches(mark(tags = listOf("Quotes"))))
        assertFalse(AnnotationFilter(query = "ahab").matches(mark(), bookTitle = "Moby-Dick"))
    }

    @Test
    fun filter_notesOnlyAndBookmarks() {
        assertFalse(AnnotationFilter(notesOnly = true).matches(mark(note = " ")))
        assertTrue(AnnotationFilter(notesOnly = true).matches(mark(note = "n")))
        assertFalse(AnnotationFilter().matches(mark(type = AnnotationType.BOOKMARK)))
        assertTrue(AnnotationFilter(includeBookmarks = true).matches(mark(type = AnnotationType.BOOKMARK)))
        assertFalse(AnnotationFilter().isActive)
        assertTrue(AnnotationFilter(notesOnly = true).isActive)
    }
}
