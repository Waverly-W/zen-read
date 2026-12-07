package com.zenread.data.library

import kotlinx.coroutines.flow.distinctUntilChanged
import com.zenread.core.common.ApplicationScope
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.BookDao
import com.zenread.core.database.asModel
import com.zenread.core.model.Book
import java.io.File
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class BookRepository @Inject constructor(
    private val dao: BookDao,
    @ApplicationScope private val appScope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val remoteFiles: Optional<RemoteBookFiles>,
) {
    // Room re-runs a query on any write to its tables (e.g. another book's progress); dropping
    // identical results spares the mapping and every downstream recomputation and recomposition.
    /** Every book, saved web articles marked ([Book.isArticle], [Book.siteName]). */
    fun observeBooks(): Flow<List<Book>> =
        dao.observeLibrary().distinctUntilChanged().map { list -> list.map { it.asModel() } }

    /** The book, marked when it is a saved web article (the reader lays those out differently). */
    suspend fun getBook(id: Long): Book? = dao.getLibraryRow(id)?.asModel()

    /** The most recently read book that is not private; null when nothing was opened yet. */
    suspend fun lastReadPublic(): Book? = dao.lastReadPublic()?.asModel()

    /** The book, or null once it has been deleted. */
    fun observeBook(id: Long): Flow<Book?> = dao.observe(id).distinctUntilChanged().map { it?.asModel() }

    /** Reading and listening time, first read and finish date of the book on this device. */
    fun observeReading(id: Long): Flow<BookReading> = dao.observeReadingSummary(id).distinctUntilChanged().map {
        BookReading(it.readMs, it.listenMs, it.firstReadAt, it.finishedAt)
    }

    /** Makes books private (shown only on the private shelf) or public again. Syncs. */
    suspend fun setHidden(ids: List<Long>, hidden: Boolean) {
        if (ids.isNotEmpty()) dao.setHidden(ids, hidden, System.currentTimeMillis())
    }

    /** Edits title and author; blank values keep the old ones. Syncs to other devices. */
    suspend fun updateMetadata(id: Long, title: String, author: String) {
        val book = dao.get(id) ?: return
        val newTitle = title.trim().ifEmpty { book.title }
        val newAuthor = author.trim()
        if (newTitle == book.title && newAuthor == book.author) return
        dao.updateMetadata(id, newTitle, newAuthor, System.currentTimeMillis())
    }

    /**
     * Makes sure the book's file is on this device, downloading it from the sync server
     * when the book came from another device and was never opened here.
     */
    suspend fun ensureFile(book: Book): BookFileState {
        if (withContext(io) { File(book.filePath).isFile }) return BookFileState.AVAILABLE
        val remote = remoteFiles.orElse(null) ?: return BookFileState.MISSING
        return try {
            if (remote.download(book)) BookFileState.AVAILABLE else BookFileState.MISSING
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            BookFileState.DOWNLOAD_FAILED
        }
    }

    /** Fire-and-forget so the write survives the reader screen closing. */
    fun saveProgress(id: Long, location: String, progress: Float) {
        appScope.launch(io) {
            dao.updateProgress(id, location, progress, System.currentTimeMillis())
        }
    }

    suspend fun delete(book: Book) = withContext(io) {
        dao.delete(book.id)
        File(book.filePath).delete()
        book.coverPath?.let { File(it).delete() }
    }
}

/** Reading statistics of one book. Times are UTC millis. */
data class BookReading(
    val readMs: Long,
    val listenMs: Long,
    /** Null if never opened on this device. */
    val firstReadAt: Long?,
    /** Null if not finished. */
    val finishedAt: Long?,
)
