package com.zenread.data.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.BookEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.model.Book
import java.io.File
import java.nio.file.Files
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bulk actions of the shelf (docs/shelf-selection.md), on more books than one statement takes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BulkBookActionsTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java).build()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val dir: File = Files.createTempDirectory("zenread-bulk").toFile()
    private val books = BookRepository(db.bookDao(), scope, Dispatchers.IO, Optional.empty(), PdfBookRepository(ApplicationProvider.getApplicationContext()))
    private val groups = BookGroupRepository(db.bookGroupDao())

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        dir.deleteRecursively()
    }

    private suspend fun addBooks(count: Int): List<Long> = (1..count).map { n ->
        db.bookDao().insert(
            BookEntity(
                title = "Book $n", author = "", format = "EPUB",
                filePath = File(dir, "$n.epub").apply { writeText("x") }.path,
                coverPath = File(dir, "$n.jpg").apply { writeText("x") }.path,
                fileHash = "hash-$n", lastLocation = null, progress = 0f, createdAt = n.toLong(), lastReadAt = null,
            ),
        )
    }

    /** Every state of the library anyone could have seen while [change] ran, up to [done]. */
    private suspend fun statesDuring(done: (List<Book>) -> Boolean, change: suspend () -> Unit): List<List<Book>> {
        val seen = CopyOnWriteArrayList<List<Book>>()
        val watching = scope.launch { books.observeBooks().collect { seen += it } }
        withTimeout(10_000) { while (seen.isEmpty()) delay(5) }
        change()
        withTimeout(10_000) { while (!done(seen.last())) delay(5) }
        watching.cancel()
        return seen
    }

    @Test
    fun setHidden_changesAllBooksAtOnce() = runBlocking {
        val ids = addBooks(MANY)
        val states = statesDuring({ list -> list.all { it.hidden } }) {
            assertEquals(MANY, books.setHidden(ids, hidden = true))
        }
        assertTrue(states.all { list -> list.count { it.hidden } in setOf(0, MANY) })
        assertEquals(1, db.syncDao().books().map { it.hiddenUpdatedAt }.distinct().size)
        assertEquals(0, books.setHidden(emptyList(), hidden = false))
    }

    @Test
    fun move_putsAllBooksInTheFolderAtOnce() = runBlocking {
        val ids = addBooks(MANY)
        val folder = groups.create("Sci-fi")
        val states = statesDuring({ list -> list.all { it.groupId == folder.id } }) {
            assertEquals(MANY, groups.move(ids, folder.id))
        }
        assertTrue(states.all { list -> list.count { it.groupId != null } in setOf(0, MANY) })
        assertEquals(MANY, groups.move(ids, null))
        assertTrue(db.syncDao().books().all { it.groupUuid == null && it.groupUpdatedAt > 0 })
    }

    @Test
    fun moveToNew_createsTheFolderWithTheBooks() = runBlocking {
        val ids = addBooks(3)
        val parent = groups.create("Fiction")
        assertEquals(2, groups.moveToNew(ids.take(2), "  Space  opera ", parent.id))
        val folder = groups.observeGroups().first().single { it.id != parent.id }
        assertEquals("Space opera", folder.name)
        assertEquals(parent.id, folder.parentId)
        assertEquals(listOf(folder.id, folder.id, null), ids.map { db.bookDao().get(it)!!.groupUuid })

        // A name that is not accepted moves nothing.
        assertTrue(runCatching { groups.moveToNew(ids, " ", null) }.isFailure)
        assertEquals(2, groups.observeGroups().first().size)
    }

    @Test
    fun deleteAll_removesRowsAndFilesAndLeavesTombstones() = runBlocking {
        val ids = addBooks(MANY + 1)
        val kept = ids.last()
        val states = statesDuring({ it.size == 1 }) {
            assertEquals("a book already gone does not count", MANY, books.deleteAll(ids.dropLast(1) + 99_999L))
        }
        assertTrue(states.all { it.size in setOf(1, MANY + 1) })
        assertEquals(listOf(kept), db.syncDao().books().map { it.id })
        val tombstones = db.syncDao().tombstones()
        assertEquals((1..MANY).mapTo(HashSet()) { "hash-$it" }, tombstones.mapTo(HashSet()) { it.syncId })
        assertTrue(tombstones.all { it.kind == SyncTombstoneEntity.KIND_BOOK && it.deletedAt > 0 })
        assertEquals(setOf("${MANY + 1}.epub", "${MANY + 1}.jpg"), dir.list()!!.toSet())
        assertFalse(File(dir, "1.epub").exists())
    }

    private companion object {
        /** More than the 999 values one statement takes before Android 12. */
        const val MANY = 2_000
    }
}
