package com.zenread.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
                .map { ReadStretchRow(it.bookId, it.pages, it.endedAt - it.startedAt, it.endedAt) }
            assertEquals(expected, rows)
        } finally {
            db.close()
        }
    }
}
