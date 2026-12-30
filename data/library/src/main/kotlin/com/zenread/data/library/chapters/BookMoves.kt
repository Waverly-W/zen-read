package com.zenread.data.library.chapters

import android.content.Context
import android.util.Log
import com.zenread.core.common.BookHolder
import com.zenread.core.common.BookMove
import com.zenread.core.common.BookMoveListener
import com.zenread.core.database.BookEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.data.library.txt.TxtEpub
import com.zenread.data.library.txt.TxtLayout
import com.zenread.data.library.txt.TxtRechapter
import com.zenread.reader.engine.BookFileRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What surrounds the database part of moving a book to a new file ([BookMover]), so that a crash
 * at any point leaves one usable book and no stray files (docs/txt-chapters.md §4):
 *
 * 1. [begin] notes the move in `files/moves/`.
 * 2. The caller puts the new file in place and commits the database.
 * 3. [finish] looks at the database to see which file won, deletes the other, and on success tells
 *    the [BookMoveListener]s. Then the note goes away.
 *
 * [recover] does step 3 for notes a killed process left behind.
 */
@Singleton
class BookMoves(
    private val db: ZenReadDatabase,
    private val filesDir: File,
    private val listeners: () -> Set<BookMoveListener>,
    private val holders: () -> Set<BookHolder>,
    private val isOpen: (File) -> Boolean,
) {
    @Inject
    constructor(
        db: ZenReadDatabase,
        @ApplicationContext context: Context,
        listeners: Provider<Set<@JvmSuppressWildcards BookMoveListener>>,
        holders: Provider<Set<@JvmSuppressWildcards BookHolder>>,
        registry: BookFileRegistry,
    ) : this(db, context.filesDir, listeners::get, holders::get, registry::isOpen)

    /** Without anything outside the main database, for tests. */
    constructor(db: ZenReadDatabase, filesDir: File) : this(db, filesDir, { emptySet() }, { emptySet() }, { false })

    /** Held by whoever moves books, from [begin] to [finish]. */
    val lock = Mutex()
    val mover = BookMover(db, filesDir)

    private val dir get() = File(filesDir, "moves")

    @Serializable
    data class Note(
        val oldHash: String,
        val newHash: String,
        val oldLayout: String,
        val newLayout: String,
        /** Listeners that already followed: positions must not be moved twice. */
        val told: Set<String> = emptySet(),
    )

    /** Whether the book's [file] is open in the reader or being read aloud. */
    fun inUse(file: File) = isOpen(file)

    fun release(bookId: Long) = holders().forEach { it.release(bookId) }

    fun begin(note: Note) {
        dir.mkdirs()
        val temp = tempFile()
        temp.writeText(Json.encodeToString(Note.serializer(), note))
        if (!temp.renameTo(noteFile(note))) throw IOException("Cannot write the note of a move")
    }

    /** A file that [recover] removes if it is left behind. */
    fun tempFile(): File = File.createTempFile("move", ".tmp", dir.apply { mkdirs() })

    suspend fun finish(note: Note) = withContext(Dispatchers.IO) {
        val book = db.syncDao().bookByHash(note.newHash)
        val old = db.syncDao().bookByHash(note.oldHash)
        if (book != null && old == null) {
            if (!File(book.filePath).isFile) rebuild(note, book)
            tell(note, book.id)
            mover.bookFile(note.oldHash).delete()
            mover.coverFile(note.oldHash).delete()
        } else if (book == null) {
            mover.bookFile(note.newHash).delete()
            mover.coverFile(note.newHash).delete()
        }
        noteFile(note).delete()
    }

    /** Finishes or undoes moves a killed process left half done. Cheap when there are none. */
    suspend fun recover() {
        if (withContext(Dispatchers.IO) { dir.list().isNullOrEmpty() }) return
        lock.lock()
        try {
            val files = withContext(Dispatchers.IO) { dir.listFiles().orEmpty() }
            for (file in files) {
                val note = if (file.extension == "json") {
                    runCatching { Json.decodeFromString(Note.serializer(), file.readText()) }.getOrNull()
                } else {
                    null
                }
                if (note != null) finish(note)
                file.delete()
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * A move that came with a sync: this device has the old file and the new one can be made from
     * it. If the bytes come out different (another system's compression), the file is left out and
     * downloaded when the book is opened, like any synced book.
     */
    private fun rebuild(note: Note, book: BookEntity) {
        val source = mover.bookFile(note.oldHash)
        if (!source.isFile) return
        val layout = TxtLayout.decode(note.newLayout) ?: return
        val temp = tempFile()
        try {
            val hash = write(source, layout, temp)
            if (hash == note.newHash) {
                if (!temp.renameTo(File(book.filePath))) Log.w(TAG, "The new file could not be put in place")
            } else {
                Log.w(TAG, "The file made here differs from the synced one")
            }
            val cover = mover.coverFile(note.oldHash)
            if (book.coverPath == mover.coverFile(note.newHash).absolutePath && cover.isFile) cover.copyTo(File(book.coverPath!!), overwrite = true)
        } catch (e: IOException) {
            Log.w(TAG, "The new file could not be made here", e)
        } finally {
            temp.delete()
        }
    }

    private suspend fun tell(note: Note, bookId: Long) {
        val mapper = LocationMapper.of(note.oldLayout, note.newLayout)
        val move = BookMove(bookId, note.oldHash, note.newHash) { mapper?.point(it) }
        val told = note.told.toMutableSet()
        for (listener in listeners()) {
            val name = listener.javaClass.name
            if (name in told) continue
            try {
                listener.onBookMoved(move)
                told += name
                begin(note.copy(told = told.toSet()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One store left behind must not keep the others from following.
                Log.w(TAG, "${listener.javaClass.simpleName} could not follow a moved book", e)
            }
        }
    }

    private fun noteFile(note: Note) = File(dir, "${note.oldHash.take(32)}-${note.newHash.take(32)}.json")

    companion object {
        private const val TAG = "BookMoves"

        /** Writes the text of [source] split as [layout] to [target] and returns the SHA-256. */
        internal fun write(source: File, layout: TxtLayout, target: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val out: OutputStream = DigestOutputStream(target.outputStream().buffered(), digest)
            out.use { TxtEpub.open(source).use { epub -> TxtRechapter.write(epub, layout, it) } }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
