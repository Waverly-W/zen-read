package com.zenread.feature.highlightchat

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HighlightCorpusTest {
    private fun book(id: Long, hidden: Boolean = false) = Book(
        id = id, title = "Book $id", author = "A", format = BookFormat.entries.first(), filePath = "", coverPath = null,
        fileHash = "h$id", lastLocation = null, progress = 0f, createdAt = 0, lastReadAt = null, hidden = hidden,
    )

    private fun annotation(id: Long, bookId: Long, type: AnnotationType = AnnotationType.HIGHLIGHT, text: String = "t$id", note: String? = null) =
        Annotation(
            id = id, bookId = bookId, type = type, cfi = "cfi$id", text = text, chapter = "c", color = "F6C945",
            note = note, position = 0f, createdAt = id, updatedAt = id,
        )

    @Test
    fun `private books bookmarks and empty marks stay out`() {
        val docs = HighlightCorpus.docs(
            books = listOf(book(1), book(2, hidden = true)),
            annotations = listOf(
                annotation(1, bookId = 1),
                annotation(2, bookId = 2),
                annotation(3, bookId = 1, type = AnnotationType.BOOKMARK),
                annotation(4, bookId = 1, type = AnnotationType.UNDERLINE, note = "  "),
                annotation(5, bookId = 1, text = " ", note = null),
                annotation(6, bookId = 99),
            ),
        )
        assertEquals(listOf(1L, 4L), docs.map { it.annotationId })
        assertNull(docs[1].note)
        assertEquals("Book 1", docs[0].bookTitle)
    }
}
