package com.zenread.data.library.chapters

import android.util.Log
import androidx.room.withTransaction
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.ChapterRule
import com.zenread.data.library.BookFileState
import com.zenread.data.library.BookRepository
import com.zenread.data.library.txt.ChapterPlan
import com.zenread.data.library.txt.CustomRuleScan
import com.zenread.data.library.txt.CustomScanResult
import com.zenread.data.library.txt.TxtEpub
import com.zenread.data.library.txt.TxtRechapter
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface RechapterResult {
    data object Done : RechapterResult

    /** The book is already split like this. */
    data object Unchanged : RechapterResult

    /** Still open in the reader. */
    data object InUse : RechapterResult
    data object NoSpace : RechapterResult

    /** Nothing was changed. */
    data object Failed : RechapterResult
}

/** Redoes the chapters of a book made from a TXT (docs/txt-chapters.md). */
@Singleton
class BookRechapter @Inject constructor(
    private val db: ZenReadDatabase,
    private val books: BookRepository,
    private val moves: BookMoves,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Whether [book] was made from a TXT and its file is on this device. */
    suspend fun canRedo(book: Book): Boolean = withContext(io) {
        book.format == BookFormat.EPUB && !book.isArticle && TxtEpub.isOurs(File(book.filePath))
    }

    /** What each preset makes of the book; rules that find nothing are left out. Null when the book cannot be read. */
    suspend fun presets(bookId: Long): Map<ChapterRule, ChapterPlan>? = withContext(io) {
        val book = books.getBook(bookId) ?: return@withContext null
        if (books.ensureFile(book) != BookFileState.AVAILABLE) return@withContext null
        try {
            TxtEpub.open(File(book.filePath)).use { TxtRechapter.scan(it, ChapterRule.PRESETS).second }
        } catch (e: IOException) {
            Log.w(TAG, "The text could not be read", e)
            null
        }
    }

    suspend fun custom(bookId: Long, rule: ChapterRule.Custom): CustomScanResult {
        val book = books.getBook(bookId) ?: return CustomScanResult.Failed
        return CustomRuleScan.run(File(book.filePath), rule)
    }

    /** Splits the book as [plan] says. Runs to its end once started. */
    suspend fun apply(bookId: Long, plan: ChapterPlan): RechapterResult = withContext(NonCancellable + io) {
        val file = File((books.getBook(bookId) ?: return@withContext RechapterResult.Failed).filePath)
        moves.release(bookId)
        // The reader closes with a short animation and saves the position on its way out.
        var waited = 0L
        while (moves.inUse(file)) {
            if (waited >= CLOSE_WAIT_MS) return@withContext RechapterResult.InUse
            delay(CLOSE_STEP_MS)
            waited += CLOSE_STEP_MS
        }
        moves.lock.withLock {
            val temp = moves.tempFile()
            try {
                replace(bookId, plan, temp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The chapters could not be redone", e)
                val full = e is IOException && (e.message?.contains("ENOSPC") == true || e.message?.contains("No space left") == true)
                if (full) RechapterResult.NoSpace else RechapterResult.Failed
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun replace(bookId: Long, plan: ChapterPlan, temp: File): RechapterResult {
        // Also writes positions that still wait.
        val book = books.getBook(bookId) ?: return RechapterResult.Failed
        val source = File(book.filePath)
        val newHash = BookMoves.write(source, plan.layout, temp)
        if (newHash == book.fileHash) return RechapterResult.Unchanged
        val chapters = TxtEpub.open(temp).use { epub ->
            // Reads the new file as a whole before anything depends on it.
            check(epub.forEachLine { _, _, _ -> } == plan.layout) { "The new file does not hold the text" }
            TxtRechapter.chapterTitles(epub, plan.layout)
        }
        val oldLayout = TxtEpub.open(source).use { epub -> epub.forEachLine { _, _, _ -> } }

        val note = BookMoves.Note(book.fileHash, newHash, oldLayout.encode(), plan.layout.encode())
        moves.begin(note)
        try {
            val target = moves.mover.bookFile(newHash)
            if (!temp.renameTo(target)) temp.copyTo(target, overwrite = true)
            book.coverPath?.let(::File)?.takeIf { it.isFile }?.copyTo(moves.mover.coverFile(newHash), overwrite = true)
            db.withTransaction {
                val row = checkNotNull(db.syncDao().bookByHash(note.oldHash)) { "The book is gone" }
                // After everything known about either file, so that this is the version that counts.
                val clocks = db.bookReplacementDao().all()
                    .filter { it.oldHash == newHash || it.newHash == note.oldHash || it.oldHash == note.oldHash }.map { it.updatedAt } +
                    db.syncDao().tombstones().filter { it.kind == SyncTombstoneEntity.KIND_BOOK && it.syncId == newHash }.map { it.deletedAt }
                val now = maxOf(System.currentTimeMillis(), row.updatedAt + 1, (clocks.maxOrNull() ?: 0) + 1)
                val step = BookReplacementEntity(note.oldHash, newHash, now, note.oldLayout, note.newLayout)
                checkNotNull(moves.mover.move(step, updatedAt = now, chapters = chapters)) { "The book could not be moved" }
                db.bookReplacementDao().upsert(step)
                db.tagDao().pruneUnused()
            }
        } finally {
            // Looks at the database: keeps the new file if the change went through, else the old.
            moves.finish(note)
        }
        return RechapterResult.Done
    }

    private companion object {
        const val TAG = "BookRechapter"
        const val CLOSE_WAIT_MS = 5_000L
        const val CLOSE_STEP_MS = 100L
    }
}
