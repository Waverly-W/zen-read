package com.zenread.feature.notes

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationFilter
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.TagUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesLibraryTest {
    private fun book(id: Long, title: String, hidden: Boolean = false) =
        Book(id, title, "", BookFormat.EPUB, "/b$id", null, "h$id", null, 0f, 0, null, hidden = hidden)

    private var nextId = 1L

    private fun mark(
        bookId: Long,
        text: String,
        color: String = "F6C945",
        note: String? = null,
        tags: List<String> = emptyList(),
        type: AnnotationType = AnnotationType.HIGHLIGHT,
    ) = Annotation(nextId++, bookId, type, "cfi$nextId", text, "", color, note, 0f, 0, 0, tags)

    private val books = listOf(book(1, "Moby-Dick"), book(2, "三体"), book(3, "Diary", hidden = true))
    private val marks = listOf(
        mark(1, "Call me Ishmael", tags = listOf("Opening")),
        mark(1, "The whale", color = "7CCB8B", note = "white", tags = listOf("whale", "opening")),
        mark(1, "a bookmark", type = AnnotationType.BOOKMARK),
        mark(2, "黑暗森林", color = "7ccb8b", tags = listOf("宇宙")),
        mark(3, "secret", tags = listOf("private")),
    )

    @Test
    fun withoutFilters_groupsPublicBooksAndListsChoices() {
        val library = NotesLibrary.build(books, marks, AnnotationFilter())
        assertEquals(listOf(1L, 2L), library.groups.map { it.book.id })
        assertEquals(3, library.shownCount)
        assertTrue(library.hasAny)
        assertEquals(listOf("F6C945", "7CCB8B"), library.colors)
        assertEquals(listOf(TagUsage("Opening", 2), TagUsage("whale", 1), TagUsage("宇宙", 1)), library.tags)
    }

    @Test
    fun filtersCombine() {
        val greenOpening = NotesLibrary.build(books, marks, AnnotationFilter(colors = setOf("7ccb8b"), tags = setOf("OPENING")))
        assertEquals(listOf("The whale"), greenOpening.groups.flatMap { it.annotations }.map { it.text })

        val search = NotesLibrary.build(books, marks, AnnotationFilter(query = "三体"))
        assertEquals("book titles match", listOf("黑暗森林"), search.groups.flatMap { it.annotations }.map { it.text })

        val notes = NotesLibrary.build(books, marks, AnnotationFilter(notesOnly = true, bookIds = setOf(2)))
        assertTrue(notes.groups.isEmpty())
        assertTrue(notes.hasAny)
    }

    @Test
    fun staleSelectionsAreIgnored() {
        val library = NotesLibrary.build(books, marks, AnnotationFilter(tags = setOf("gone"), bookIds = setOf(99)))
        assertEquals(3, library.shownCount)
        assertFalse(library.filter.isActive)
    }

    @Test
    fun oneIndexServesEveryFilter() {
        val index = NotesIndex.build(books, marks)
        val filters = listOf(
            AnnotationFilter(),
            AnnotationFilter(query = "WHALE"),
            AnnotationFilter(query = "三体", colors = setOf("7ccb8b")),
            AnnotationFilter(tags = setOf("opening"), notesOnly = true),
            AnnotationFilter(tags = setOf("gone"), bookIds = setOf(99)),
        )
        filters.forEach { filter -> assertEquals(NotesLibrary.build(books, marks, filter), index.filter(filter)) }
    }
}
