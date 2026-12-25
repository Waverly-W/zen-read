package com.zenread.data.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.BookEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Undoing the deletion of an annotation ([AnnotationRepository.restore]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AnnotationRestoreTest {
    private lateinit var db: ZenReadDatabase
    private lateinit var repository: AnnotationRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AnnotationRepository(db.annotationDao(), db.tagDao(), Dispatchers.Unconfined)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun restore_bringsBackEverythingUnderANewIdentity() = runTest {
        val deleted = markWithTags(addBook())
        val oldUuid = db.annotationDao().get(deleted.id)!!.uuid
        repository.delete(deleted.id)
        assertEquals(emptyList<Annotation>(), repository.observeAll().first())
        assertEquals(emptyList<String>(), db.tagDao().names())

        val restored = repository.restore(deleted)!!

        // Same content, creation time and tags; only the row, its clock and its identity are new.
        assertEquals(deleted, restored.copy(id = deleted.id, updatedAt = deleted.updatedAt))
        assertEquals(listOf(restored), repository.observeAll().first())
        assertNotEquals(oldUuid, db.annotationDao().get(restored.id)!!.uuid)
    }

    @Test
    fun restore_keepsAMarkMadeOnTheSameRangeMeanwhile() = runTest {
        val bookId = addBook()
        val deleted = markWithTags(bookId)
        repository.delete(deleted.id)
        val again = repository.upsert(bookId, deleted.type, deleted.cfi, "text", "chapter", "00FF00", 0.5f)

        assertEquals(again, repository.restore(deleted))
        assertEquals(listOf(again), repository.observeAll().first())
    }

    @Test
    fun restore_isNullWhenTheBookIsGone() = runTest {
        val deleted = markWithTags(addBook())
        repository.delete(deleted.id)

        assertNull(repository.restore(deleted.copy(bookId = 999)))
    }

    private suspend fun addBook(): Long = db.bookDao().insert(
        BookEntity(
            title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = null,
            fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
        ),
    )

    private suspend fun markWithTags(bookId: Long): Annotation {
        val mark = repository.upsert(
            bookId, AnnotationType.HIGHLIGHT, "epubcfi(/6/4!/4/2)", "text", "chapter", "F6C945", 0.5f, note = "a note",
        )
        return repository.setTags(mark.id, listOf("history", "quotes"))!!
    }
}
