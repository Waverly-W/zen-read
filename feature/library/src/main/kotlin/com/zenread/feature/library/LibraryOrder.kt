package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.LibrarySort
import java.text.Collator
import java.util.Locale

/**
 * Books matching [query] (case-insensitive, in the title or the author) in [sort] order.
 * Titles and authors compare with the locale's [Collator], so Chinese sorts by pinyin under a
 * Chinese locale. Ties fall back to the most recently read.
 */
internal fun List<Book>.arrange(
    query: String,
    sort: LibrarySort,
    collator: Collator = Collator.getInstance(Locale.getDefault()),
): List<Book> {
    val needle = query.trim()
    val matching = if (needle.isEmpty()) {
        this
    } else {
        filter { it.title.contains(needle, ignoreCase = true) || it.author.contains(needle, ignoreCase = true) }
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
