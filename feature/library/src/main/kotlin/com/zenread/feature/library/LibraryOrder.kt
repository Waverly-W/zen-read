package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.LibraryKind
import com.zenread.core.model.LibrarySort
import java.text.CollationKey
import java.text.Collator
import java.util.Locale

/** Most recently read first; a book never opened counts from when it was added. */
internal val byLastRead = compareByDescending<Book> { it.lastReadAt ?: it.createdAt }.thenByDescending { it.id }

/**
 * Books on the shelf [shelf] picks that are of [kind] and match [query] (case-insensitive, in the
 * title, the author or an article's site), in [sort] order. Without a query that is the books directly in the folder (at the top
 * level: those in no folder); a query searches the folder and every folder below it. A book
 * whose folder is not in [tree] (deleted, or not synced yet) is at the top level. Private books
 * are only on [ShelfFilter.Private].
 * Titles and authors compare with the locale's [Collator], so Chinese sorts by pinyin under a
 * Chinese locale. Ties fall back to the most recently read.
 * Collation keys are computed once per book instead of on every comparison; comparing keys
 * gives the same order as [Collator.compare].
 */
internal fun List<Book>.arrange(
    query: String,
    sort: LibrarySort,
    shelf: ShelfFilter = ShelfFilter.Root,
    tree: FolderTree? = null,
    collator: Collator = Collator.getInstance(Locale.getDefault()),
    kind: LibraryKind = LibraryKind.ALL,
): List<Book> {
    val needle = query.trim()
    // No tree: a flat library, every book on the top level.
    val within = (shelf as? ShelfFilter.Folder)?.let { tree?.subtree(it.id) }.orEmpty()
    val matching = filter { book ->
        val folder = tree?.folderOf(book)
        val onShelf = when (shelf) {
            ShelfFilter.Private -> book.hidden
            ShelfFilter.Root -> !book.hidden && (needle.isNotEmpty() || folder == null)
            is ShelfFilter.Folder -> !book.hidden && if (needle.isEmpty()) folder == shelf.id else folder in within
        }
        onShelf && kind.matches(book) && (
            needle.isEmpty() ||
                book.title.contains(needle, ignoreCase = true) ||
                book.author.contains(needle, ignoreCase = true) ||
                book.siteName?.contains(needle, ignoreCase = true) == true
            )
    }
    fun keys(text: (Book) -> String): Map<Book, CollationKey> =
        matching.associateWithTo(java.util.IdentityHashMap(matching.size)) { collator.getCollationKey(text(it).trim()) }
    val comparator = when (sort) {
        LibrarySort.RECENT -> byLastRead
        LibrarySort.TITLE -> {
            val titles = keys { it.title }
            compareBy<Book> { titles.getValue(it) }.then(byLastRead)
        }
        // Books without an author go last.
        LibrarySort.AUTHOR -> {
            val titles = keys { it.title }
            val authors = keys { it.author }
            compareBy<Book> { it.author.isBlank() }
                .thenBy { authors.getValue(it) }
                .thenBy { titles.getValue(it) }
                .then(byLastRead)
        }
        LibrarySort.ADDED -> compareByDescending<Book> { it.createdAt }.then(byLastRead)
        LibrarySort.PROGRESS -> compareByDescending<Book> { it.progress }.then(byLastRead)
    }
    return matching.sortedWith(comparator)
}

/**
 * The "recently read" row: books of [kind] that have been opened, most recent first, from every
 * folder. Private books stay on the private shelf.
 */
internal fun List<Book>.recentlyRead(limit: Int = RECENT_LIMIT, kind: LibraryKind = LibraryKind.ALL): List<Book> =
    filter { !it.hidden && it.lastReadAt != null && kind.matches(it) }
        .sortedWith(byLastRead)
        .take(limit)

internal const val RECENT_LIMIT = 12

/**
 * Folders directly inside [parent] (null: the top level), each with how many public books its
 * subtree holds, how many subfolders, and up to [covers] of those books for its cover, most
 * recently read first. Only books of [kind] count; with a filter other than [LibraryKind.ALL],
 * folders holding none of them are left out (an empty folder still shows under "All").
 */
internal fun List<Book>.folderEntries(
    tree: FolderTree,
    parent: String?,
    covers: Int = FOLDER_COVERS,
    kind: LibraryKind = LibraryKind.ALL,
): List<FolderEntry> {
    val direct = HashMap<String, MutableList<Book>>()
    forEach { book -> if (!book.hidden && kind.matches(book)) tree.folderOf(book)?.let { direct.getOrPut(it) { ArrayList() } += book } }
    return tree.childrenOf(parent).mapNotNull { group ->
        val below = tree.subtree(group.id)
        val inside = below.flatMap { direct[it].orEmpty() }
        if (kind != LibraryKind.ALL && inside.isEmpty()) return@mapNotNull null
        FolderEntry(
            group = group,
            books = inside.size,
            folders = below.size - 1,
            covers = inside.sortedWith(byLastRead).take(covers),
        )
    }
}

internal const val FOLDER_COVERS = 4
