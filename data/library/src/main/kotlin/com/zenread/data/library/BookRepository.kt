package com.zenread.data.library

import com.zenread.core.common.ApplicationScope
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.BookDao
import com.zenread.core.database.asModel
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.model.Book
import java.io.File
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class BookRepository @Inject constructor(
    private val dao: BookDao,
    @ApplicationScope private val appScope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val remoteFiles: Optional<RemoteBookFiles>,
    private val pdfBooks: PdfBookRepository,
) {
    private val positions = ProgressWriter(CoroutineScope(appScope.coroutineContext + io), LISTENING_SAVE_MILLIS) {
        dao.updateProgress(it.bookId, it.location, it.progress, it.readAt)
    }

    /**
     * Every book, saved web articles marked ([Book.isArticle], [Book.siteName]).
     *
     * Room re-runs a query on any write to its tables (e.g. another book's progress); dropping
     * identical results spares the mapping and every downstream recomputation and recomposition.
     * Both happen off the main thread, where the shelf collects this: the list is the whole library.
     */
    fun observeBooks(): Flow<List<Book>> =
        dao.observeLibrary().distinctUntilChanged().map { list -> list.map { it.asModel() } }.flowOn(Dispatchers.Default)

    /** The book, marked when it is a saved web article (the reader lays those out differently). */
    suspend fun getBook(id: Long): Book? {
        positions.flush()
        return dao.getLibraryRow(id)?.asModel()
    }

    /** The most recently read book that is not private; null when nothing was opened yet. */
    suspend fun lastReadPublic(): Book? = dao.lastReadPublic()?.asModel()

    /** The book, or null once it has been deleted. */
    fun observeBook(id: Long): Flow<Book?> = dao.observe(id).distinctUntilChanged().map { it?.asModel() }

    /** Reading and listening time, first read and finish date of the book on this device. */
    fun observeReading(id: Long): Flow<BookReading> = dao.observeReadingSummary(id).distinctUntilChanged().map {
        BookReading(it.readMs, it.listenMs, it.firstReadAt, it.finishedAt)
    }

    /**
     * Makes books private (shown only on the private shelf) or public again, all in one
     * transaction. Syncs. Returns how many books there were. A PDF and its text version have the
     * same content, so making one private takes the other along; making one public does not.
     */
    suspend fun setHidden(ids: List<Long>, hidden: Boolean): Int {
        if (ids.isEmpty()) return 0
        val all = if (hidden) (ids + otherVersions(ids.toSet())).distinct() else ids
        return dao.setHiddenAll(all, hidden, System.currentTimeMillis())
    }

    private suspend fun otherVersions(ids: Set<Long>): List<Long> = buildList {
        for ((pdfHash, textHash) in pdfBooks.textVersions()) {
            val pdf = dao.findByHash(pdfHash)?.id ?: continue
            val text = dao.findByHash(textHash)?.id ?: continue
            if (pdf in ids) add(text)
            if (text in ids) add(pdf)
        }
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
    fun saveProgress(id: Long, location: String, progress: Float) =
        positions.save(ReadingPosition(id, location, progress, System.currentTimeMillis()))

    /**
     * [saveProgress] for the read-aloud cursor, which moves about twice a second: written every
     * few seconds, so listening does not re-run every query on the books table that often.
     * [getBook] still returns the latest position.
     */
    fun saveListeningProgress(id: Long, location: String, progress: Float) =
        positions.saveSoon(ReadingPosition(id, location, progress, System.currentTimeMillis()))

    suspend fun delete(book: Book) = withContext(io) {
        dao.delete(book.id)
        File(book.filePath).delete()
        book.coverPath?.let { File(it).delete() }
    }

    /**
     * [delete] for many books: the rows go in one transaction, then the files. Returns how many
     * books were deleted; ids that are already gone do not count.
     */
    suspend fun deleteAll(ids: List<Long>): Int = withContext(io) {
        val deleted = dao.deleteAll(ids, System.currentTimeMillis())
        // The rows are gone, so nothing would find these files again: finish even when cancelled.
        withContext(NonCancellable) {
            deleted.forEach { book ->
                File(book.filePath).delete()
                book.coverPath?.let { File(it).delete() }
            }
        }
        deleted.size
    }

    private companion object {
        const val LISTENING_SAVE_MILLIS = 5_000L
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
