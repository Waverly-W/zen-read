package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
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

    private fun ids(sort: LibrarySort, query: String = "") = books.arrange(query, sort, collator).map { it.id }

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

    @Test
    fun `chinese titles sort by pinyin under a chinese collator`() {
        val list = listOf(book(1, "红楼梦"), book(2, "三国演义"), book(3, "西游记"))
        val sorted = list.arrange("", LibrarySort.TITLE, Collator.getInstance(Locale.SIMPLIFIED_CHINESE))
        assertEquals(listOf("红楼梦", "三国演义", "西游记"), sorted.map { it.title })
    }
}
