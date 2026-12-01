package com.zenread.feature.highlightchat

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.data.ai.highlights.HighlightDoc

/** What the highlight chat may read: the same annotations the Notes page shows. */
internal object HighlightCorpus {
    /**
     * Highlights and underlines with text (notes included), of books that are not private.
     * Private books stay out even while the private shelf is unlocked: that state lives only in
     * the library screen's memory, and the Notes page leaves them out the same way (§21).
     */
    fun docs(books: List<Book>, annotations: List<Annotation>): List<HighlightDoc> {
        val visible = books.filterNot { it.hidden }.associateBy { it.id }
        return annotations.mapNotNull { annotation ->
            val book = visible[annotation.bookId] ?: return@mapNotNull null
            if (annotation.type == AnnotationType.BOOKMARK) return@mapNotNull null
            if (annotation.text.isBlank() && !annotation.hasNote) return@mapNotNull null
            HighlightDoc(
                annotationId = annotation.id,
                bookId = book.id,
                bookTitle = book.title,
                bookAuthor = book.author,
                chapter = annotation.chapter,
                cfi = annotation.cfi,
                text = annotation.text,
                note = annotation.note?.takeIf { it.isNotBlank() },
                color = annotation.color,
                tags = annotation.tags,
                position = annotation.position,
                createdAt = annotation.createdAt,
            )
        }
    }
}
