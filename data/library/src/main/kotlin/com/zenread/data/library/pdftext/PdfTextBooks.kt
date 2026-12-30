package com.zenread.data.library.pdftext

import android.content.Context
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.BookDao
import com.zenread.core.database.BookEntity
import com.zenread.core.database.asModel
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.library.BookFileState
import com.zenread.data.library.BookImporter
import com.zenread.data.library.BookRepository
import com.zenread.data.library.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * PDFs and their text versions (docs/pdf-reflow.md §4, §5): makes one, finds the other of the two,
 * and translates places between them. The link is kept on this device; where it is missing (the
 * books came by sync), the page map inside the EPUB says which PDF it belongs to.
 */
@Singleton
class PdfTextBooks @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: BookDao,
    private val books: BookRepository,
    private val importer: BookImporter,
    private val converter: PdfTextConverter,
    private val links: PdfBookRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()

    /** The text version of a PDF, or the PDF of a text version, while it is in the library. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeOther(book: Book): Flow<Book?> {
        val hash = when (book.format) {
            BookFormat.PDF -> links.textVersion(book.fileHash)
            BookFormat.EPUB -> links.pdfOf(book.fileHash)
            else -> flowOf(null)
        }
        return hash.flatMapLatest { if (it == null) flowOf(null) else dao.observeByHash(it) }
            .map { it?.asModel() }
            .distinctUntilChanged()
    }

    /** Learns from the file of an EPUB which PDF it was made from, when this device does not know. */
    suspend fun recognize(book: Book) {
        if (book.format != BookFormat.EPUB || links.pdfOf(book.fileHash).first() != null) return
        pageMap(book.filePath)?.let { links.setTextVersion(it.pdfHash, book.fileHash) }
    }

    /** Where [cfi] of [from] is in [to], the other of the two books; null when unknown. */
    suspend fun placeIn(to: Book, from: Book, cfi: String?): String? {
        if (cfi == null) return null
        if (to.format == BookFormat.PDF) return pageMap(from.filePath)?.pageFor(cfi)?.let(PdfPageMap::pdfCfi)
        if (books.ensureFile(to) != BookFileState.AVAILABLE) return null
        return PdfPageMap.pdfPage(cfi)?.let { page -> pageMap(to.filePath)?.cfiFor(page) }
    }

    /**
     * The text version of [pdf]: the one in the library, or a new one made now, with the author,
     * cover, folder and private mark of the PDF. Throws [PdfTextException].
     */
    suspend fun convert(pdf: Book, onProgress: (Float) -> Unit): Book = mutex.withLock {
        val title = context.getString(R.string.pdf_text_title, pdf.title)
        existing(pdf, title)?.let { found ->
            links.setTextVersion(pdf.fileHash, found.fileHash)
            // Made while the PDF was public: a private PDF has no public copy.
            if (dao.get(pdf.id)?.hidden == true && !found.hidden) books.setHidden(listOf(found.id), true)
            return found.asModel()
        }
        if (books.ensureFile(pdf) != BookFileState.AVAILABLE) throw PdfTextException(PdfTextException.Reason.MISSING_FILE)
        val file = withContext(io) { File.createTempFile("pdf-text", ".epub", context.cacheDir) }
        try {
            converter.convert(pdf, title, file, onProgress)
            // From here on it is quick; stopping halfway would leave a book nothing links to.
            withContext(NonCancellable) {
                val id = importer.importDerived(file, pdf.id, title)
                    ?: throw PdfTextException(PdfTextException.Reason.MISSING_FILE)
                val made = dao.get(id) ?: throw PdfTextException(PdfTextException.Reason.MISSING_FILE)
                links.setTextVersion(pdf.fileHash, made.fileHash)
                made.asModel()
            }
        } finally {
            withContext(NonCancellable + io) { file.delete() }
        }
    }

    private suspend fun existing(pdf: Book, title: String): BookEntity? {
        links.textVersion(pdf.fileHash).first()?.let { hash -> dao.findByHash(hash)?.let { return it } }
        val epubs = dao.byFormat(BookFormat.EPUB.name)
        // Synced and not downloaded: only the name tells, so fetch it and look.
        epubs.filter { it.title == title && !File(it.filePath).isFile }.forEach { books.ensureFile(it.asModel()) }
        return epubs.firstOrNull { pageMap(it.filePath)?.pdfHash == pdf.fileHash }
    }

    private suspend fun pageMap(path: String): PdfPageMap? = withContext(io) { PdfPageMap.read(File(path)) }
}
