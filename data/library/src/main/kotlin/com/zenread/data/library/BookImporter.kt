package com.zenread.data.library

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.BookDao
import com.zenread.core.database.BookEntity
import com.zenread.core.model.BookFormat
import com.zenread.data.library.chapters.RechapteredBooks
import com.zenread.data.library.txt.TxtToEpub
import com.zenread.reader.comic.ComicArchiveRepacker
import com.zenread.reader.comic.LibarchiveArchive
import com.zenread.reader.engine.BookParseException
import com.zenread.reader.engine.MetadataExtractor
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface ImportOutcome {
    val fileName: String

    /**
     * [restored]: the book was already in the library (synced from another device) and only its
     * missing file came with this import.
     */
    data class Imported(override val fileName: String, val bookId: Long, val restored: Boolean = false) : ImportOutcome
    /** [bookId] is the book already in the library with the same file hash. */
    data class Duplicate(override val fileName: String, val bookId: Long? = null) : ImportOutcome
    data class Unsupported(override val fileName: String) : ImportOutcome
    data class Failed(
        override val fileName: String,
        val reason: String,
        val kind: ImportFailure = ImportFailure.OTHER,
    ) : ImportOutcome
}

/** Why a file could not be imported, for messages. */
enum class ImportFailure {
    /** A password-protected PDF. */
    ENCRYPTED,

    /** Not a readable book of its format (damaged, or not what its extension says). */
    UNREADABLE,

    /** The file could not be opened: gone, moved, or its storage removed. */
    MISSING,
    NO_SPACE,
    OTHER,
}

/**
 * Copies picked documents into app storage (`files/books/<sha256>.<ext>`),
 * reads metadata through foliate-js, stores the cover, and inserts the row.
 *
 * TXT files are converted to EPUB first ([TxtToEpub]) and then stored as
 * ordinary EPUB books. The conversion is deterministic, so the same TXT
 * always gets the same hash and a re-import is reported as a duplicate.
 * CBR, CB7 and CBT comics are repacked as CBZ the same way ([ComicArchiveRepacker]).
 */
@Singleton
class BookImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: BookDao,
    private val metadata: MetadataExtractor,
    private val rechaptered: RechapteredBooks,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val booksDir get() = File(context.filesDir, "books").apply { mkdirs() }
    private val coversDir get() = File(context.filesDir, "covers").apply { mkdirs() }

    // One import at a time: hashing and WebView parsing are heavy, and serializing
    // makes duplicate detection race-free.
    private val mutex = Mutex()

    suspend fun import(uris: List<Uri>): List<ImportOutcome> = mutex.withLock {
        uris.map { uri ->
            val name = withContext(io) { displayName(uri) } ?: uri.lastPathSegment ?: "book"
            importOne(name) { context.contentResolver.openInputStream(uri) }
        }
    }

    /** One document, e.g. a file in a picked folder, named [name] (which picks the format). */
    suspend fun importDocument(uri: Uri, name: String): ImportOutcome = mutex.withLock {
        importOne(name) { context.contentResolver.openInputStream(uri) }
    }

    /**
     * Imports a local [file] exactly like a picked document named [displayName] (the name picks
     * the format and, for TXT, the title). The file is copied; the caller keeps and deletes it.
     */
    suspend fun importFile(file: File, displayName: String): ImportOutcome = mutex.withLock {
        importOne(displayName) { file.inputStream() }
    }

    /**
     * Adds the EPUB [file], made from the book [sourceId], under [title] with that book's author,
     * cover, folder and private mark (docs/pdf-reflow.md §4). The caller keeps and deletes [file].
     * Null when the source is gone.
     */
    suspend fun importDerived(file: File, sourceId: Long, title: String): Long? = mutex.withLock {
        val (staged, hash) = withContext(io) { copyAndHash { file.inputStream() } }
        val target = File(booksDir, "$hash.${BookFormat.EPUB.primaryExtension}")
        withContext(io) { if (!staged.renameTo(target)) staged.copyTo(target, overwrite = true).also { staged.delete() } }
        val cover = withContext(io) {
            dao.get(sourceId)?.coverPath?.let(::File)?.takeIf { it.isFile }?.copyTo(File(coversDir, hash), overwrite = true)
        }
        val id = dao.insertDerived(
            BookEntity(
                title = title,
                author = "",
                format = BookFormat.EPUB.name,
                filePath = target.absolutePath,
                coverPath = cover?.absolutePath,
                fileHash = hash,
                lastLocation = null,
                progress = 0f,
                createdAt = System.currentTimeMillis(),
                lastReadAt = null,
            ),
            sourceId,
        )
        if (id == null && dao.findByHash(hash) == null) withContext(io) {
            target.delete()
            cover?.delete()
        }
        id
    }

    private suspend fun importOne(name: String, open: () -> InputStream?): ImportOutcome {
        val isTxt = TxtToEpub.isTxt(name)
        val isComicArchive = ComicArchiveRepacker.isRepackable(name)
        // TXT and CBR / CB7 / CBT are not BookFormats: they are stored as the EPUB or CBZ they
        // convert to.
        val format = when {
            isTxt -> BookFormat.EPUB
            isComicArchive -> BookFormat.CBZ
            else -> BookFormat.fromFileName(name) ?: return ImportOutcome.Unsupported(name)
        }
        var staged: File? = null
        return try {
            val (tmp, hash) = withContext(io) {
                when {
                    isTxt -> convertTxt(open, name)
                    isComicArchive -> repackComic(open, name)
                    else -> copyAndHash(open)
                }
            }
            staged = tmp
            val existing = dao.findByHash(hash)
            if (existing != null) {
                // A book synced from another device whose file was never downloaded:
                // importing the same file supplies it.
                val missing = File(existing.filePath)
                if (missing.exists()) return ImportOutcome.Duplicate(name, existing.id)
                withContext(io) {
                    missing.parentFile?.mkdirs()
                    if (!tmp.renameTo(missing)) tmp.copyTo(missing, overwrite = true)
                }
                staged = null
                return ImportOutcome.Imported(name, existing.id, restored = true)
            }

            // The file of a book whose chapters were redone since (docs/txt-chapters.md §6).
            withContext(io) { rechaptered.find(hash, tmp) }?.let { (id, restored) ->
                return if (restored) ImportOutcome.Imported(name, id, restored = true) else ImportOutcome.Duplicate(name, id)
            }

            val target = File(booksDir, "$hash.${format.primaryExtension}")
            withContext(io) { if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true) }
            staged = target

            val meta = metadata.extract(target, format)
            val cover = meta.coverDataUrl?.let { withContext(io) { saveCover(hash, it) } }
            val id = dao.insert(
                BookEntity(
                    title = meta.title ?: name.substringBeforeLast('.'),
                    author = meta.author.orEmpty(),
                    format = format.name,
                    filePath = target.absolutePath,
                    coverPath = cover?.absolutePath,
                    fileHash = hash,
                    lastLocation = null,
                    progress = 0f,
                    createdAt = System.currentTimeMillis(),
                    lastReadAt = null,
                ),
            )
            staged = null
            ImportOutcome.Imported(name, id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BookImporter", "Import failed: $name", e)
            ImportOutcome.Failed(name, e.message ?: e.javaClass.simpleName, failureOf(e))
        } finally {
            staged?.delete()
        }
    }

    private fun failureOf(e: Exception): ImportFailure = when {
        e is BookParseException && e.message?.startsWith("Encrypted") == true -> ImportFailure.ENCRYPTED
        e is BookParseException -> ImportFailure.UNREADABLE
        e is IOException && e.message?.contains("ENOSPC") == true -> ImportFailure.NO_SPACE
        e is IOException && e.message?.contains("No space left", ignoreCase = true) == true -> ImportFailure.NO_SPACE
        e is FileNotFoundException || e is SecurityException || e.message == CANNOT_OPEN -> ImportFailure.MISSING
        else -> ImportFailure.OTHER
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun copyAndHash(open: () -> InputStream?): Pair<File, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val tmp = File.createTempFile("import", ".tmp", booksDir)
        open()?.use { input ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        } ?: error(CANNOT_OPEN)
        return tmp to digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies the TXT locally (it is read several times), then writes the EPUB while hashing it. */
    private fun convertTxt(open: () -> InputStream?, name: String): Pair<File, String> {
        val (txt, _) = copyAndHash(open)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val epub = File.createTempFile("import", ".tmp", booksDir)
            try {
                DigestOutputStream(epub.outputStream().buffered(), digest).use { out ->
                    val result = TxtToEpub.convert(name, { FileInputStream(txt) }, out)
                    Log.i(
                        "BookImporter",
                        "TXT converted: ${result.charset}, ${result.documents} documents, " +
                            "${result.tocEntries} TOC entries, headings=${result.headingsFound}",
                    )
                }
            } catch (e: Throwable) {
                epub.delete()
                throw e
            }
            return epub to digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            txt.delete()
        }
    }

    /**
     * Copies the archive locally (libarchive needs a seekable file), extracts its pages, deletes
     * the copy, then writes the CBZ while hashing it. Work files live in the cache directory, so
     * a crash mid-import leaves nothing behind in app storage for long.
     */
    private fun repackComic(open: () -> InputStream?, name: String): Pair<File, String> {
        val (source, _) = copyAndHash(open)
        val workDir = File(context.cacheDir, "repack-${UUID.randomUUID()}")
        try {
            val extracted = LibarchiveArchive(source).use { ComicArchiveRepacker.extract(it, workDir) }
            source.delete()
            extracted.use {
                val digest = MessageDigest.getInstance("SHA-256")
                val cbz = File.createTempFile("import", ".tmp", booksDir)
                try {
                    DigestOutputStream(cbz.outputStream().buffered(), digest).use { out ->
                        ComicArchiveRepacker.writeCbz(extracted, out)
                    }
                } catch (e: Throwable) {
                    cbz.delete()
                    throw e
                }
                Log.i("BookImporter", "Comic repacked: $name, ${extracted.pages.size} pages, comicInfo=${extracted.comicInfo != null}")
                return cbz to digest.digest().joinToString("") { "%02x".format(it) }
            }
        } finally {
            source.delete()
            workDir.deleteRecursively()
        }
    }

    private fun saveCover(hash: String, dataUrl: String): File? {
        val comma = dataUrl.indexOf(',')
        if (comma < 0 || !dataUrl.substring(0, comma).endsWith(";base64")) return null
        val bytes = runCatching { Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT) }.getOrNull()
            ?: return null
        // The declared MIME type is unreliable (MOBI covers come as octet-stream);
        // keep the bytes only if Android can decode them as an image.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return File(coversDir, hash).apply { writeBytes(bytes) }
    }

    companion object {
        private const val CANNOT_OPEN = "Cannot open file"

        /** Whether a file named [name] is something [import] accepts: a book format, TXT or a comic archive. */
        fun isSupported(name: String): Boolean =
            TxtToEpub.isTxt(name) || ComicArchiveRepacker.isRepackable(name) || BookFormat.fromFileName(name) != null
    }
}
