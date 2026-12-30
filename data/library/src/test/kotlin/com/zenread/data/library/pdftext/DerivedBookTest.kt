package com.zenread.data.library.pdftext

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.BookEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.data.library.BookRepository
import java.util.Optional
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the text version takes over from its PDF in the library (docs/pdf-reflow.md §4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DerivedBookTest {
    private lateinit var db: ZenReadDatabase
    private val dao get() = db.bookDao()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun book(hash: String, hidden: Boolean = false, group: String? = null, author: String = "") = BookEntity(
        title = hash, author = author, format = "EPUB", filePath = "/$hash", coverPath = null, fileHash = hash,
        lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null, groupUuid = group, hidden = hidden,
    )

    @Test
    fun takesAuthorFolderAndPrivacy() = runTest {
        val source = dao.insert(book("pdf", hidden = true, group = "g", author = "张三"))
        val made = dao.get(dao.insertDerived(book("text"), source)!!)!!
        assertEquals(listOf("张三", "g", true), listOf(made.author, made.groupUuid, made.hidden))
        assertTrue(made.hiddenUpdatedAt > 0 && made.groupUpdatedAt > 0)
    }

    @Test
    fun publicAndUngroupedStaysSo() = runTest {
        val made = dao.get(dao.insertDerived(book("text"), dao.insert(book("pdf")))!!)!!
        assertFalse(made.hidden)
        assertEquals(0L, made.hiddenUpdatedAt)
        assertNull(made.groupUuid)
    }

    @Test
    fun theSameFileAlreadyThereBecomesPrivateToo() = runTest {
        val existing = dao.insert(book("text"))
        val source = dao.insert(book("pdf", hidden = true))
        assertEquals(existing, dao.insertDerived(book("text"), source))
        assertTrue(dao.get(existing)!!.hidden)
    }

    @Test
    fun makingOnePrivateTakesTheOtherAlong() = runTest {
        val links = PdfBookRepository(ApplicationProvider.getApplicationContext<Context>())
        val books = BookRepository(dao, backgroundScope, Dispatchers.Unconfined, Optional.empty(), links)
        val pdf = dao.insert(book("pdf"))
        val text = dao.insert(book("text"))
        val other = dao.insert(book("other"))
        links.setTextVersion("pdf", "text")
        links.setTextVersion("deleted", "gone")

        assertEquals(2, books.setHidden(listOf(pdf), hidden = true))
        assertEquals(listOf(true, true, false), listOf(pdf, text, other).map { dao.get(it)!!.hidden })
        assertEquals(1, books.setHidden(listOf(pdf), hidden = false))
        assertEquals(listOf(false, true), listOf(pdf, text).map { dao.get(it)!!.hidden })
        books.setHidden(listOf(text), hidden = true)
        assertTrue(dao.get(pdf)!!.hidden)
    }

    @Test
    fun nothingWithoutTheSource() = runTest {
        assertNull(dao.insertDerived(book("text"), 99))
        assertNull(dao.findByHash("text"))
    }
}
