package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.BookGroup
import com.zenread.core.model.LibraryKind
import com.zenread.core.model.LibrarySort
import java.text.Collator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryOrderTest {
    private fun book(id: Long, title: String, author: String = "", created: Long = id, read: Long? = null, progress: Float = 0f) =
        Book(
            id = id, title = title, author = author, format = BookFormat.EPUB, filePath = "", coverPath = null,
            fileHash = "$id", lastLocation = null, progress = progress, createdAt = created, lastReadAt = read,
        )

    private val collator = Collator.getInstance(Locale.ENGLISH)
    private val dune = book(1, "Dune", "Frank Herbert", created = 10, read = 500, progress = 0.4f)
    private val emma = book(2, "emma", "Jane Austen", created = 30, progress = 0f)
    private val anon = book(3, "Beowulf", "", created = 20, read = 100, progress = 0.9f)
    private val books = listOf(dune, emma, anon)

    private fun ids(sort: LibrarySort, query: String = "") = books.arrange(query, sort, collator = collator).map { it.id }

    @Test
    fun `recent uses last read, falling back to when added`() {
        assertEquals(listOf(1L, 3L, 2L), ids(LibrarySort.RECENT))
    }

    @Test
    fun `title and author sort with the collator, unknown authors last`() {
        assertEquals(listOf(3L, 1L, 2L), ids(LibrarySort.TITLE))
        assertEquals(listOf(1L, 2L, 3L), ids(LibrarySort.AUTHOR))
    }

    @Test
    fun `added and progress sort newest and furthest first`() {
        assertEquals(listOf(2L, 3L, 1L), ids(LibrarySort.ADDED))
        assertEquals(listOf(3L, 1L, 2L), ids(LibrarySort.PROGRESS))
    }

    @Test
    fun `search matches title or author, ignoring case and outer spaces`() {
        assertEquals(listOf(2L), ids(LibrarySort.RECENT, "  EMMA "))
        assertEquals(listOf(1L), ids(LibrarySort.RECENT, "herbert"))
        assertEquals(emptyList<Long>(), ids(LibrarySort.RECENT, "tolstoy"))
    }

    private val tree = FolderTree(
        listOf(
            BookGroup("top", "Fiction", 1),
            BookGroup("sub", "Sci-fi", 2, parentId = "top"),
        ),
        collator,
    )

    @Test
    fun `a folder shows its own books, the top level those in no folder`() {
        val filed = listOf(
            dune.copy(groupId = "sub"),
            emma.copy(groupId = "gone"),
            anon.copy(groupId = "top"),
        )
        fun shelf(filter: ShelfFilter, query: String = "") =
            filed.arrange(query, LibrarySort.RECENT, filter, tree, collator).map { it.id }
        // A book whose folder no longer exists is at the top level.
        assertEquals(listOf(2L), shelf(ShelfFilter.Root))
        assertEquals(listOf(3L), shelf(ShelfFilter.Folder("top")))
        assertEquals(listOf(1L), shelf(ShelfFilter.Folder("sub")))
        assertEquals(emptyList<Long>(), shelf(ShelfFilter.Folder("gone")))
        // Searching looks through the folder and every folder below it.
        assertEquals(listOf(1L), shelf(ShelfFilter.Folder("top"), "dune"))
        assertEquals(listOf(1L), shelf(ShelfFilter.Root, "dune"))
        assertEquals(emptyList<Long>(), shelf(ShelfFilter.Folder("sub"), "beowulf"))
    }

    @Test
    fun `private books show only on the private shelf`() {
        val list = listOf(dune.copy(hidden = true), emma, anon.copy(groupId = "top", hidden = true))
        fun shelf(filter: ShelfFilter, query: String = "") =
            list.arrange(query, LibrarySort.RECENT, filter, tree, collator).map { it.id }
        assertEquals(listOf(2L), shelf(ShelfFilter.Root))
        assertEquals(emptyList<Long>(), shelf(ShelfFilter.Folder("top")))
        assertEquals(listOf(1L, 3L), shelf(ShelfFilter.Private))
        // Searching the library does not find private books.
        assertEquals(emptyList<Long>(), shelf(ShelfFilter.Root, "dune"))
        assertEquals(listOf(1L), shelf(ShelfFilter.Private, "dune"))
    }

    @Test
    fun `shelf filter keys round-trip`() {
        listOf(ShelfFilter.Root, ShelfFilter.Folder("3f2a")).forEach {
            assertEquals(it, ShelfFilter.fromKey(it.key))
        }
        assertEquals(ShelfFilter.Root, ShelfFilter.fromKey(null))
        // The old "not in a group" shelf opens the top level.
        assertEquals(ShelfFilter.Root, ShelfFilter.fromKey("*none"))
    }

    @Test
    fun `chinese titles sort by pinyin under a chinese collator`() {
        val list = listOf(book(1, "红楼梦"), book(2, "三国演义"), book(3, "西游记"))
        val sorted = list.arrange("", LibrarySort.TITLE, collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE))
        assertEquals(listOf("红楼梦", "三国演义", "西游记"), sorted.map { it.title })
    }

    @Test
    fun `recently read spans every folder, skips unread and private books`() {
        val inFolder = dune.copy(groupId = "f")
        val secret = book(4, "Secret", read = 900).copy(hidden = true)
        val recent = listOf(inFolder, emma, anon, secret).recentlyRead()
        assertEquals(listOf(1L, 3L), recent.map { it.id })
        assertEquals(listOf(1L), listOf(inFolder, anon).recentlyRead(limit = 1).map { it.id })
    }

    @Test
    fun `the kind filter splits books from articles, and search finds an article's site`() {
        val article = book(4, "Why Rust", created = 40, read = 600).copy(isArticle = true, siteName = "Example Blog")
        val list = books + article
        fun kind(kind: LibraryKind, query: String = "") =
            list.arrange(query, LibrarySort.RECENT, collator = collator, kind = kind).map { it.id }
        assertEquals(listOf(4L, 1L, 3L, 2L), kind(LibraryKind.ALL))
        assertEquals(listOf(1L, 3L, 2L), kind(LibraryKind.BOOKS))
        assertEquals(listOf(4L), kind(LibraryKind.ARTICLES))
        assertEquals(listOf(4L), kind(LibraryKind.ALL, query = "example"))
        assertEquals(emptyList<Long>(), kind(LibraryKind.BOOKS, query = "example"))
        assertEquals(listOf(4L), list.recentlyRead(kind = LibraryKind.ARTICLES).map { it.id })
        assertEquals(listOf(1L, 3L), list.recentlyRead(kind = LibraryKind.BOOKS).map { it.id })
    }

    @Test
    fun `folder covers come from the whole subtree, most recently read first`() {
        val tree = FolderTree(
            listOf(BookGroup("f", "Fiction", 1), BookGroup("c", "Classics", 2, parentId = "f")),
            collator,
        )
        val shelf = listOf(
            dune.copy(groupId = "f"),
            emma.copy(groupId = "c"),
            anon.copy(groupId = "c"),
            book(4, "Secret", read = 900).copy(groupId = "f", hidden = true),
            book(5, "Loose", read = 1000),
        )
        val top = shelf.folderEntries(tree, parent = null)
        assertEquals(listOf("f"), top.map { it.group.id })
        assertEquals(3, top.single().books)
        assertEquals(1, top.single().folders)
        assertEquals(listOf(1L, 3L, 2L), top.single().covers.map { it.id })
        assertEquals(listOf(3L), shelf.folderEntries(tree, parent = "f", covers = 1).single().covers.map { it.id })
    }

    @Test
    fun `under a kind filter folders count only that kind and hide when it has none`() {
        val tree = FolderTree(listOf(BookGroup("f", "Fiction", 1), BookGroup("w", "Web", 2)), collator)
        val article = book(4, "Why Rust", read = 600).copy(isArticle = true, groupId = "w")
        val shelf = listOf(dune.copy(groupId = "f"), emma.copy(groupId = "w"), article)
        assertEquals(listOf("f", "w"), shelf.folderEntries(tree, parent = null).map { it.group.id })
        val articles = shelf.folderEntries(tree, parent = null, kind = LibraryKind.ARTICLES)
        assertEquals(listOf("w"), articles.map { it.group.id })
        assertEquals(1, articles.single().books)
        assertEquals(listOf(4L), articles.single().covers.map { it.id })
        val books = shelf.folderEntries(tree, parent = null, kind = LibraryKind.BOOKS)
        assertEquals(listOf(1, 1), books.map { it.books })
    }

    @Test
    fun `the recent sort and the recently read row share one order`() {
        val tie = book(4, "Tie", created = 1, read = 500) // same moment as dune: higher id first
        val list = listOf(dune, emma, anon, tie)
        val sorted = list.arrange("", LibrarySort.RECENT, collator = collator).map { it.id }
        assertEquals(listOf(4L, 1L, 3L, 2L), sorted)
        assertEquals(sorted, list.sortedWith(byLastRead).map { it.id })
        // The row leaves out the book never opened, but keeps the same order.
        assertEquals(listOf(4L, 1L, 3L), list.recentlyRead().map { it.id })
    }
}
