package com.zenread.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadingStatsDaoTest {
    @Test
    fun readStretchesBetween_keepsOnlyReadStretchesOfTheDays() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            val dao = db.readingStatsDao()
            fun session(uuid: String, mode: String, startedAt: Long, endedAt: Long, day: Long, pages: Int) =
                ReadingSessionEntity(uuid, bookId, mode, startedAt, endedAt, day, 0, pages)
            dao.upsertSession(session("b", ReadingSessionEntity.MODE_READ, 5_000, 65_000, 10, 7))
            dao.upsertSession(session("a", ReadingSessionEntity.MODE_READ, 1_000, 2_000, 10, 1))
            dao.upsertSession(session("listen", ReadingSessionEntity.MODE_LISTEN, 3_000, 9_000, 10, 4))
            dao.upsertSession(session("old", ReadingSessionEntity.MODE_READ, 0, 500, 2, 3))

            val rows = dao.observeReadStretchesBetween(5, 12).first()

            assertEquals(
                listOf(ReadStretchRow(bookId, 1, 1_000, 2_000), ReadStretchRow(bookId, 7, 60_000, 65_000)),
                rows,
            )
            // Same as filtering the full rows, as the pace did before.
            val expected = dao.observeSessionsBetween(5, 12).first()
                .filter { it.mode == ReadingSessionEntity.MODE_READ }
                .map { ReadStretchRow(it.bookId!!, it.pages, it.endedAt - it.startedAt, it.endedAt) }
            assertEquals(expected, rows)
        } finally {
            db.close()
        }
    }

    @Test
    fun articleStretches_countPerDayAndMoveToTheSavedArticle() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.readingStatsDao()
            val url = "https://example.com/a"
            fun preview(uuid: String, startedAt: Long, endedAt: Long) = ReadingSessionEntity(
                uuid, null, ReadingSessionEntity.MODE_READ, startedAt, endedAt, 10, 0, 1, articleUrl = url,
            )
            dao.upsertSession(preview("p1", 0, 60_000))
            dao.upsertSession(preview("p2", 100_000, 130_000))
            assertNull(dao.articleBookId(url))
            // Counted in the day, in no book list.
            assertEquals(90_000L, dao.observeDayTotals().first().single().durationMs)
            assertTrue(dao.observeBookTotals().first().isEmpty())
            assertTrue(dao.observeReadStretchesBetween(0, 20).first().isEmpty())

            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "Article", author = "", format = "EPUB", filePath = "/f", coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            db.articleDao().upsert(ArticleEntity(bookId, url, "Example", savedAt = 5, updatedAt = 5))
            assertEquals(bookId, dao.articleBookId(url))
            dao.attachArticleSessions(bookId)

            val sessions = dao.sessions()
            assertTrue(sessions.all { it.bookId == bookId && it.articleUrl == null })
            assertEquals(90_000L, dao.observeBookTotals().first().single().totalMs)
            // Deleting the article takes its time with it, like any book.
            db.bookDao().delete(bookId)
            assertTrue(dao.sessions().isEmpty())
        } finally {
            db.close()
        }
    }
}
