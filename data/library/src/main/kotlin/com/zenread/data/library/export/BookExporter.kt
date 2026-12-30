package com.zenread.data.library.export

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import android.util.Log
import com.zenread.core.common.IoDispatcher
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.library.txt.EpubParts
import com.zenread.reader.engine.HeadlessBook
import com.zenread.reader.engine.HeadlessBookException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

class ExportException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** The book's file is not on this device (synced from another one, not downloaded). */
        MISSING_FILE,

        /** The book could not be opened or had nothing to convert. */
        UNREADABLE,

        /** The chosen file could not be written. */
        WRITE_FAILED,
    }
}

/**
 * Exports a book to a document the user picked (docs/book-export.md). The original file is
 * copied as it is; conversions open the book with foliate-js in an offscreen WebView
 * ([HeadlessBook]), the same parser the reader uses, and write the result with
 * [EpubAssembler] or as plain text.
 */
@Singleton
class BookExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val headless: HeadlessBook,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** The name and type to offer in the save dialog when exporting [book] as [format]. */
    suspend fun target(book: Book, format: ExportFormat): ExportTarget {
        val extension = when (format) {
            ExportFormat.ORIGINAL -> withContext(io) {
                val head = runCatching {
                    File(book.filePath).inputStream().use { input ->
                        val buffer = ByteArray(BookExports.HEAD_BYTES)
                        var read = 0
                        while (read < buffer.size) {
                            val n = input.read(buffer, read, buffer.size - read)
                            if (n < 0) break
                            read += n
                        }
                        buffer.copyOf(read)
                    }
                }.getOrDefault(ByteArray(0))
                BookExports.originalExtension(book.format, head)
            }
            ExportFormat.EPUB -> "epub"
            ExportFormat.TXT -> "txt"
        }
        return BookExports.target(book.title, book.author, extension)
    }

    /**
     * Writes [book] as [format] to [destination]. [onProgress] gets (done, total) sections while
     * converting. On failure or cancellation the destination document is deleted, so no empty or
     * half-written file is left where the user saved it.
     */
    suspend fun export(
        book: Book,
        format: ExportFormat,
        destination: Uri,
        onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val file = File(book.filePath)
        if (!file.isFile) throw ExportException(ExportException.Reason.MISSING_FILE)
        require(format in BookExports.formatsFor(book.format)) { "Cannot export ${book.format} as $format" }
        val temp = withContext(io) {
            File(context.cacheDir, "export").apply { mkdirs() }.let { File.createTempFile("book", ".tmp", it) }
        }
        try {
            val source = when (format) {
                ExportFormat.ORIGINAL -> file
                ExportFormat.EPUB -> temp.also { convertToEpub(book, file, it, onProgress) }
                ExportFormat.TXT -> temp.also { convertToText(book, file, it, onProgress) }
            }
            withContext(io) {
                try {
                    val out = context.contentResolver.openOutputStream(destination, "wt")
                        ?: throw IOException("No stream for $destination")
                    out.use { stream -> source.inputStream().use { it.copyTo(stream) } }
                } catch (e: IOException) {
                    throw ExportException(ExportException.Reason.WRITE_FAILED, e)
                } catch (e: SecurityException) {
                    throw ExportException(ExportException.Reason.WRITE_FAILED, e)
                }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + io) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
            }
            if (e is CancellationException || e is ExportException) throw e
            Log.w(TAG, "Export of ${book.id} as $format failed", e)
            throw ExportException(ExportException.Reason.UNREADABLE, e)
        } finally {
            withContext(NonCancellable + io) { temp.delete() }
        }
    }

    private suspend fun convertToEpub(book: Book, file: File, temp: File, onProgress: suspend (Int, Int) -> Unit) {
        val script = withContext(io) { context.assets.open(SCRIPT).use { it.readBytes().decodeToString() } }
        open(file, book.format) {
            evaluate(script)
            val meta = call("meta", "zenExportMeta('meta')", META_TIMEOUT_MS)
            val count = meta["count"]?.jsonPrimitive?.intOrNull ?: 0
            if (count == 0) throw ExportException(ExportException.Reason.UNREADABLE)
            val sections = (meta["sections"] as? JsonArray).orEmpty().map { it as? JsonObject }
            val toc = (meta["toc"] as? JsonArray).orEmpty().mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val href = obj["href"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                ExportTocEntry(
                    label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    href = href,
                    level = obj["level"]?.jsonPrimitive?.intOrNull ?: 1,
                )
            }
            val language = language(meta["language"]?.jsonPrimitive?.contentOrNull, book.title)
            val stream = withContext(io) { temp.outputStream().buffered() }
            try {
                val epub = withContext(io) {
                    EpubAssembler(stream, book.title, book.author.ifBlank { null }, language, identifier(book)).also {
                        addCover(it, book)
                    }
                }
                var written = 0
                onProgress(0, count)
                for (index in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val section = sections.getOrNull(index)
                    if (section?.get("load")?.jsonPrimitive?.booleanOrNull != false) {
                        val result = call("s$index", "zenExportSection('s$index', $index)")
                        val html = result["html"]?.jsonPrimitive?.contentOrNull
                        val linear = section?.get("linear")?.jsonPrimitive?.booleanOrNull != false
                        withContext(io) {
                            (result["resources"] as? JsonArray).orEmpty().forEach { res -> addResource(epub, res as? JsonObject) }
                            if (html != null) {
                                epub.addDocument(index, html, linear)
                                written++
                            }
                        }
                    }
                    onProgress(index + 1, count)
                }
                if (written == 0) throw ExportException(ExportException.Reason.UNREADABLE)
                withContext(io) { epub.finish(toc) }
            } finally {
                withContext(NonCancellable + io) { stream.close() }
            }
        }
    }

    private suspend fun convertToText(book: Book, file: File, temp: File, onProgress: suspend (Int, Int) -> Unit) {
        val script = withContext(io) { context.assets.open(SCRIPT).use { it.readBytes().decodeToString() } }
        open(file, book.format) {
            evaluate(script)
            val count = evaluate("reader.view.book.sections.length").toIntOrNull() ?: 0
            if (count == 0) throw ExportException(ExportException.Reason.UNREADABLE)
            val writer = withContext(io) { TxtExportWriter(temp.bufferedWriter(Charsets.UTF_8), book.title, book.author) }
            try {
                onProgress(0, count)
                for (index in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val result = call("t$index", "zenExportText('t$index', $index)")
                    val paragraphs = (result["paragraphs"] as? JsonArray).orEmpty()
                        .mapNotNull { it.jsonPrimitive.contentOrNull }
                    withContext(io) { writer.section(paragraphs) }
                    onProgress(index + 1, count)
                }
                if (writer.paragraphs == 0) throw ExportException(ExportException.Reason.UNREADABLE)
            } finally {
                withContext(NonCancellable + io) { writer.close() }
            }
        }
    }

    private suspend fun <T> open(file: File, format: BookFormat, block: suspend HeadlessBook.Session.() -> T): T =
        try {
            headless.open(file, format, RESULT_HANDLER, block)
        } catch (e: HeadlessBookException) {
            throw ExportException(ExportException.Reason.UNREADABLE, e)
        }

    private fun addResource(epub: EpubAssembler, res: JsonObject?) {
        res ?: return
        val name = res["name"]?.jsonPrimitive?.contentOrNull ?: return
        val type = res["type"]?.jsonPrimitive?.contentOrNull ?: return
        val bytes = res["text"]?.jsonPrimitive?.contentOrNull?.encodeToByteArray()
            ?: res["data"]?.jsonPrimitive?.contentOrNull?.let { Base64.decode(it, Base64.DEFAULT) }
            ?: return
        epub.addResource(name, type, bytes)
    }

    private fun identifier(book: Book): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("zenread-export:${book.fileHash}".encodeToByteArray())
        return "urn:uuid:" + EpubParts.uuidFrom(digest)
    }

    internal companion object {
        private const val TAG = "BookExporter"
        private const val SCRIPT = "export/book-export.js"
        private const val RESULT_HANDLER = "zenExportResult"
        private const val META_TIMEOUT_MS = 120_000L

        /** Puts the book's cover into [epub], when there is one. */
        fun addCover(epub: EpubAssembler, book: Book) {
            val cover = book.coverPath?.let(::File)?.takeIf { it.isFile } ?: return
            val bytes = runCatching { cover.readBytes() }.getOrNull() ?: return
            val (type, extension) = when {
                bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg" to "jpg"
                bytes.size > 8 && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() -> "image/png" to "png"
                bytes.size > 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp" to "webp"
                else -> return
            }
            epub.addResource("res/cover.$extension", type, bytes, cover = true)
        }

        /** The book's language tag, or a guess from its title when the book names none. */
        private fun language(declared: String?, title: String): String {
            val tag = declared?.trim()?.takeIf { Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*").matches(it) && it != "und" }
            if (tag != null) return tag
            return if (title.any { it in '\u3400'..'\u9FFF' || it in '\uF900'..'\uFAFF' }) "zh" else "en"
        }
    }
}

/** Plain-text export: title and author, then each section's paragraphs, one per line. */
internal class TxtExportWriter(private val out: java.io.Writer, title: String, author: String) {
    var paragraphs = 0
        private set

    init {
        out.write(title.trim())
        out.write("\n")
        if (author.isNotBlank()) {
            out.write(author.trim())
            out.write("\n")
        }
    }

    /** A blank line before every section; each paragraph on its own line. */
    fun section(texts: List<String>) {
        val lines = texts.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return
        out.write("\n")
        for (line in lines) {
            out.write(line)
            out.write("\n")
        }
        paragraphs += lines.size
    }

    fun close() = out.close()
}
