package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.LibrarySort
import java.text.Collator
import java.util.Locale

/**
 * Books on the shelf [shelf] picks that match [query] (case-insensitive, in the title or the
 * author), in [sort] order. A book whose group is not in [groupIds] (deleted, or not synced yet)
 * counts as ungrouped. Private books are only on [ShelfFilter.Private].
 * Titles and authors compare with the locale's [Collator], so Chinese sorts by pinyin under a
 * Chinese locale. Ties fall back to the most recently read.
 */
internal fun List<Book>.arrange(
    query: String,
    sort: LibrarySort,
    shelf: ShelfFilter = ShelfFilter.All,
    groupIds: Set<String> = emptySet(),
    collator: Collator = Collator.getInstance(Locale.getDefault()),
): List<Book> {
    val needle = query.trim()
    val matching = filter { book ->
        val group = book.groupId?.takeIf { it in groupIds }
        val onShelf = when (shelf) {
            ShelfFilter.Private -> book.hidden
            ShelfFilter.All -> !book.hidden
            ShelfFilter.Ungrouped -> !book.hidden && group == null
            is ShelfFilter.Group -> !book.hidden && group == shelf.id
        }
        onShelf && (
            needle.isEmpty() ||
                book.title.contains(needle, ignoreCase = true) ||
                book.author.contains(needle, ignoreCase = true)
            )
    }
    val recent = compareByDescending<Book> { it.lastReadAt ?: it.createdAt }.thenByDescending { it.id }
    val byTitle = Comparator<Book> { a, b -> collator.compare(a.title.trim(), b.title.trim()) }
    val comparator = when (sort) {
        LibrarySort.RECENT -> recent
        LibrarySort.TITLE -> byTitle.then(recent)
        // Books without an author go last.
        LibrarySort.AUTHOR -> compareBy<Book> { it.author.isBlank() }
            .then { a, b -> collator.compare(a.author.trim(), b.author.trim()) }
            .then(byTitle)
            .then(recent)
        LibrarySort.ADDED -> compareByDescending<Book> { it.createdAt }.then(recent)
        LibrarySort.PROGRESS -> compareByDescending<Book> { it.progress }.then(recent)
    }
    return matching.sortedWith(comparator)
}
