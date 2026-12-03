package com.zenread.feature.notes

import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationFilter
import com.zenread.core.model.AnnotationTags
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.HighlightColor
import com.zenread.core.model.TagUsage

data class BookNotes(val book: Book, val annotations: List<Annotation>)

/** Everything the notes list shows: the matching notes and the choices for each filter. */
data class NotesLibrary(
    /** Matching notes grouped by book, most recently read book first. */
    val groups: List<BookNotes>,
    /** Whether there is any note at all (before filtering). */
    val hasAny: Boolean,
    /** Books with notes, for the book filter (same order as the list). */
    val books: List<Book>,
    /** Colors in use (RRGGBB), menu colors first, for the color filter. */
    val colors: List<String>,
    /** Tags in use, most used first. */
    val tags: List<TagUsage>,
    val filter: AnnotationFilter,
) {
    val shownCount: Int get() = groups.sumOf { it.annotations.size }

    companion object {
        /**
         * Groups [annotations] (highlights and underlines; bookmarks are left out) under their
         * books in [books] order, skipping private books, and applies [filter]. Selections that
         * no longer exist (a deleted book, tag or color) are ignored rather than hiding everything.
         */
        fun build(books: List<Book>, annotations: List<Annotation>, filter: AnnotationFilter): NotesLibrary =
            NotesIndex.build(books, annotations).filter(filter)
    }
}

/**
 * The part of [NotesLibrary] that depends only on the books and annotations (grouping, colors
 * and tag counts), so a change of search text or filter does not recompute it.
 */
class NotesIndex private constructor(
    private val byBook: Map<Long, List<Annotation>>,
    private val withNotes: List<Book>,
    private val hasAny: Boolean,
    private val colorsInUse: Set<String>,
    private val colors: List<String>,
    private val tagCounts: Map<String, Int>,
    private val tags: List<TagUsage>,
) {
    /** The notes list for [filter]; see [NotesLibrary.build]. */
    fun filter(filter: AnnotationFilter): NotesLibrary {
        val effective = filter.copy(
            bookIds = filter.bookIds.filterTo(HashSet()) { it in byBook },
            colors = filter.colors.filterTo(HashSet()) { it.uppercase() in colorsInUse },
            tags = filter.tags.filterTo(HashSet()) { it.lowercase() in tagCounts },
            includeBookmarks = false,
        )
        val groups = withNotes.mapNotNull { book ->
            byBook.getValue(book.id)
                .filter { effective.matches(it, book.title) }
                .takeIf { it.isNotEmpty() }
                ?.let { BookNotes(book, it) }
        }
        return NotesLibrary(groups, hasAny, withNotes, colors, tags, effective)
    }

    companion object {
        fun build(books: List<Book>, annotations: List<Annotation>): NotesIndex {
            val publicBooks = books.filterNot { it.hidden }
            val publicIds = publicBooks.mapTo(HashSet()) { it.id }
            val marks = annotations.filter { it.type != AnnotationType.BOOKMARK && it.bookId in publicIds }
            val byBook = marks.groupBy { it.bookId }
            val withNotes = publicBooks.filter { it.id in byBook }

            val colorsInUse = marks.mapTo(LinkedHashSet()) { it.color.uppercase() }
            val menuOrder = HighlightColor.entries.map { it.hex }
            val colors = menuOrder.filter { it in colorsInUse } + colorsInUse.filter { it !in menuOrder }.sorted()

            val tagCounts = HashMap<String, Int>()
            val tagSpelling = HashMap<String, String>()
            marks.forEach { mark ->
                mark.tags.forEach { tag ->
                    val key = tag.lowercase()
                    tagCounts[key] = (tagCounts[key] ?: 0) + 1
                    tagSpelling.putIfAbsent(key, tag)
                }
            }
            val tags = tagCounts.entries
                .map { TagUsage(tagSpelling.getValue(it.key), it.value) }
                .sortedWith(compareByDescending<TagUsage> { it.count }.thenBy(AnnotationTags.ORDER) { it.name })

            return NotesIndex(byBook, withNotes, marks.isNotEmpty(), colorsInUse, colors, tagCounts, tags)
        }
    }
}
