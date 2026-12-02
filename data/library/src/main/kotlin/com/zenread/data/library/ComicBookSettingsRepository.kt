package com.zenread.data.library

import com.zenread.core.database.ComicBookSettingsDao
import com.zenread.core.database.asModel
import com.zenread.core.database.toEntity
import com.zenread.core.model.ComicBookSettings
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * A comic's own reader settings (docs/comic-reader.md §7), overriding the global
 * `ComicSettingsRepository` defaults. A row exists only once the user changed something in the
 * reader; auto-detected values are never written. Combine with the global settings through
 * `com.zenread.core.model.effective`.
 */
@Singleton
class ComicBookSettingsRepository internal constructor(
    private val dao: ComicBookSettingsDao,
    private val now: () -> Long,
) {
    @Inject constructor(dao: ComicBookSettingsDao) : this(dao, System::currentTimeMillis)

    /** The book's overrides; all null (follow the global settings) while it has none. */
    fun observe(bookId: Long): Flow<ComicBookSettings> =
        dao.observe(bookId).map { it?.asModel() ?: ComicBookSettings() }.distinctUntilChanged()

    /**
     * Applies the user's change. Writes the row (with a new clock) only when [transform] changes
     * something, so a no-op change does not create a row for the book.
     */
    suspend fun update(bookId: Long, transform: (ComicBookSettings) -> ComicBookSettings) {
        dao.update(bookId) { row ->
            val current = row?.asModel() ?: ComicBookSettings()
            val next = transform(current)
            if (next == current) null else next.toEntity(bookId, updatedAt = now())
        }
    }

    /**
     * Forgets the book's reading overrides so it follows the global settings again. A PDF read
     * as a comic stays one ([ComicBookSettings.pdfAsComic] is not a reading setting).
     */
    suspend fun clear(bookId: Long) {
        if (dao.get(bookId)?.pdfAsComic == true) {
            update(bookId) { ComicBookSettings(pdfAsComic = true) }
        } else {
            dao.delete(bookId)
        }
    }

    /** Opens the PDF [bookId] in the comic reader ([asComic]) or the PDF reader from now on. */
    suspend fun setPdfAsComic(bookId: Long, asComic: Boolean) = update(bookId) { it.copy(pdfAsComic = asComic) }
}
