package com.zenread.data.library

import com.zenread.core.database.ComicBookSettingsDao
import com.zenread.core.database.ComicBookSettingsEntity
import com.zenread.core.model.ComicBookSettings
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.ComicWidePage
import com.zenread.core.model.effective
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicBookSettingsRepositoryTest {
    private val dao = FakeDao()
    private var clock = 100L
    private val repository = ComicBookSettingsRepository(dao, now = { clock })

    @Test
    fun `a book without a row follows the global settings`() = runBlocking {
        assertEquals(ComicBookSettings(), repository.observe(BOOK).first())
        assertNull("observing never writes", dao.rows.value[BOOK])
    }

    @Test
    fun `update writes the change with the current clock`() = runBlocking {
        repository.update(BOOK) { it.copy(readingMode = ComicReadingMode.PAGED_RTL) }
        val row = dao.rows.value.getValue(BOOK)
        assertEquals("PAGED_RTL", row.readingMode)
        assertNull(row.scaleType)
        assertEquals(100L, row.updatedAt)

        clock = 200
        repository.update(BOOK) { it.copy(doublePage = ComicDoublePage.ON, spreadOffset = 1, widePage = ComicWidePage.SPLIT) }
        assertEquals(
            ComicBookSettings(
                readingMode = ComicReadingMode.PAGED_RTL,
                doublePage = ComicDoublePage.ON,
                spreadOffset = 1,
                widePage = ComicWidePage.SPLIT,
            ),
            repository.observe(BOOK).first(),
        )
        assertEquals("SPLIT", dao.rows.value.getValue(BOOK).splitWide)
        assertEquals(200L, dao.rows.value.getValue(BOOK).updatedAt)
    }

    @Test
    fun `an update that changes nothing writes nothing`() = runBlocking {
        repository.update(BOOK) { it }
        assertNull("no row for a no-op", dao.rows.value[BOOK])

        repository.update(BOOK) { it.copy(cropBorders = true) }
        clock = 300
        repository.update(BOOK) { it.copy(cropBorders = true) }
        assertEquals("clock not bumped", 100L, dao.rows.value.getValue(BOOK).updatedAt)
    }

    @Test
    fun `clear makes the book follow the global settings again`() = runBlocking {
        repository.update(BOOK) { it.copy(readingMode = ComicReadingMode.WEBTOON) }
        repository.clear(BOOK)
        assertNull(dao.rows.value[BOOK])
        assertEquals(ComicBookSettings(), repository.observe(BOOK).first())
    }

    @Test
    fun `clear keeps a pdf read as a comic in the comic reader`() = runBlocking {
        repository.setPdfAsComic(BOOK, true)
        repository.update(BOOK) { it.copy(readingMode = ComicReadingMode.WEBTOON) }
        repository.clear(BOOK)
        assertEquals(ComicBookSettings(pdfAsComic = true), repository.observe(BOOK).first())

        repository.setPdfAsComic(BOOK, false)
        repository.clear(BOOK)
        assertNull(dao.rows.value[BOOK])
    }

    @Test
    fun `stored overrides win over detection in the effective settings`() = runBlocking {
        val global = ComicSettings(readingMode = ComicReadingMode.PAGED_LTR)
        assertEquals(
            ComicReadingMode.WEBTOON,
            effective(global, repository.observe(BOOK).first(), detected = ComicReadingMode.WEBTOON).readingMode,
        )
        repository.update(BOOK) { it.copy(readingMode = ComicReadingMode.PAGED_VERTICAL) }
        assertEquals(
            ComicReadingMode.PAGED_VERTICAL,
            effective(global, repository.observe(BOOK).first(), detected = ComicReadingMode.WEBTOON).readingMode,
        )
    }

    private class FakeDao : ComicBookSettingsDao {
        val rows = MutableStateFlow<Map<Long, ComicBookSettingsEntity>>(emptyMap())

        override fun observe(bookId: Long): Flow<ComicBookSettingsEntity?> = rows.map { it[bookId] }

        override suspend fun get(bookId: Long): ComicBookSettingsEntity? = rows.value[bookId]

        override suspend fun upsert(settings: ComicBookSettingsEntity) {
            rows.value += settings.bookId to settings
        }

        override suspend fun delete(bookId: Long) {
            rows.value -= bookId
        }
    }

    private companion object {
        const val BOOK = 7L
    }
}
