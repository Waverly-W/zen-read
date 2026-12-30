package com.zenread.data.library.pdftext

import android.content.Context
import android.util.Base64
import com.zenread.core.common.IoDispatcher
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.library.export.BookExporter
import com.zenread.data.library.export.EpubAssembler
import com.zenread.data.library.txt.EpubParts
import com.zenread.reader.engine.HeadlessBook
import com.zenread.reader.engine.HeadlessBookException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Why a PDF could not be turned into a text book. */
class PdfTextException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** Most pages are pictures; there is no text to take out. */
        SCANNED,

        /** Damaged, or it needs a password. */
        UNREADABLE,

        /** The file is not on this device and could not be fetched. */
        MISSING_FILE,

        /** The system WebView runs the old engine, which cannot do this. */
        OLD_WEBVIEW,
        NO_SPACE,
    }
}

/**
 * Turns a PDF into an EPUB (docs/pdf-reflow.md). pdf.js reads the pages one by one in an offscreen
 * WebView ([HeadlessBook], `pdf-text.js`); what it finds waits in a file, not in memory, until
 * [PdfTextLayout] has made paragraphs of it.
 */
class PdfTextConverter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val headless: HeadlessBook,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Writes the text version of [book], named [title], to [target]. [onProgress] goes from 0 to 1. */
    suspend fun convert(book: Book, title: String, target: File, onProgress: (Float) -> Unit) {
        val spool = withContext(io) { File.createTempFile("pdf-text", ".tmp", context.cacheDir) }
        try {
            val script = withContext(io) { context.assets.open(SCRIPT).use { it.readBytes().decodeToString() } }
            headless.open(File(book.filePath), BookFormat.PDF, RESULT_HANDLER) {
                evaluate(script)
                val meta = ask("meta", "zenPdfTextMeta('meta')")
                if (meta["unsupported"]?.jsonPrimitive?.booleanOrNull == true) throw PdfTextException(PdfTextException.Reason.OLD_WEBVIEW)
                val count = meta["pages"]?.jsonPrimitive?.intOrNull ?: 0
                if (count == 0) throw PdfTextException(PdfTextException.Reason.UNREADABLE)
                refuseScanned(count)
                extract(count, spool) { onProgress(it * EXTRACTED) }
                write(book, title, count, outline(meta), spool, target) { onProgress(EXTRACTED + it * (1 - EXTRACTED)) }
            }
        } catch (e: TimeoutCancellationException) {
            // Before CancellationException, which it is: nobody cancelled, a page never answered.
            currentCoroutineContext().ensureActive()
            throw PdfTextException(PdfTextException.Reason.UNREADABLE, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HeadlessBookException) {
            throw PdfTextException(PdfTextException.Reason.UNREADABLE, e)
        } catch (e: IOException) {
            val full = e.message.orEmpty().let { "ENOSPC" in it || "No space left" in it }
            throw PdfTextException(if (full) PdfTextException.Reason.NO_SPACE else PdfTextException.Reason.UNREADABLE, e)
        } finally {
            withContext(NonCancellable + io) { spool.delete() }
        }
    }

    /** A look at a few pages, so a long scanned book is refused in seconds and not after all of it. */
    private suspend fun HeadlessBook.Session.refuseScanned(count: Int) {
        val sample = (0 until SAMPLE).map { (it * 2 + 1) * count / (SAMPLE * 2) }.distinct()
        val withText = sample.count { index ->
            (ask("c$index", "zenPdfTextCount('c$index', $index)")["chars"]?.jsonPrimitive?.intOrNull ?: 0) >= SOME_TEXT
        }
        if (sample.size >= SAMPLE && withText * 5 < sample.size) throw PdfTextException(PdfTextException.Reason.SCANNED)
    }

    /** Reads every page into [spool], one line of JSON each. */
    private suspend fun HeadlessBook.Session.extract(count: Int, spool: File, onProgress: (Float) -> Unit) {
        val writer: BufferedWriter = withContext(io) { spool.bufferedWriter() }
        var text = 0
        var pictures = 0
        try {
            for (index in 0 until count) {
                currentCoroutineContext().ensureActive()
                val page = ask("p$index", "zenPdfTextPage('p$index', $index)")
                when {
                    page["picture"]?.jsonPrimitive?.booleanOrNull == true -> pictures++
                    page["blank"]?.jsonPrimitive?.booleanOrNull != true -> text++
                }
                withContext(io) {
                    writer.write(page.toString())
                    writer.newLine()
                }
                onProgress((index + 1f) / count)
            }
        } finally {
            withContext(NonCancellable + io) { writer.close() }
        }
        if (text == 0 || pictures > text) throw PdfTextException(PdfTextException.Reason.SCANNED)
    }

    private suspend fun HeadlessBook.Session.write(
        book: Book,
        title: String,
        count: Int,
        outline: List<PdfOutlineEntry>,
        spool: File,
        target: File,
        onProgress: (Float) -> Unit,
    ) {
        val job = currentCoroutineContext()
        val blocks = withContext(io) {
            PdfTextLayout.blocks { pages(spool).onEach { job.ensureActive() } }
        }
        if (blocks.none { it.kind != BlockKind.PICTURE }) throw PdfTextException(PdfTextException.Reason.SCANNED)
        val language = PdfTextEpub.language(blocks)
        val plan = PdfTextPlan.of(blocks, outline) { first, last -> partLabel(language, first + 1, last + 1) }
        val pictures = blocks.count { it.kind == BlockKind.PICTURE }
        var drawn = 0
        val out = withContext(io) { target.outputStream().buffered() }
        try {
            withContext(io) {
                val epub = EpubAssembler(out, title, book.author.ifBlank { null }, language, identifier(book))
                BookExporter.addCover(epub, book)
                PdfTextEpub(epub, book.fileHash, count, title, language).write(blocks, plan) { page ->
                    job.ensureActive()
                    val image = ask("i$page", "zenPdfTextImage('i$page', $page)")
                    onProgress((++drawn).toFloat() / pictures)
                    image["jpeg"]?.jsonPrimitive?.contentOrNull?.let { Base64.decode(it, Base64.DEFAULT) }
                }
            }
        } finally {
            withContext(NonCancellable + io) { out.close() }
        }
        onProgress(1f)
    }

    /** One helper call; on the main thread, where the WebView lives. */
    private suspend fun HeadlessBook.Session.ask(key: String, script: String): JsonObject {
        val answer = withContext(Dispatchers.Main) { call(key, script) }
        if ("error" in answer) throw PdfTextException(PdfTextException.Reason.UNREADABLE)
        return answer
    }

    private fun partLabel(language: String, first: Int, last: Int): String {
        val pages = if (first == last) "$first" else "$first–$last"
        return if (language == "zh") "第 $pages 页" else "Pages $pages"
    }

    internal companion object {
        private const val SCRIPT = "pdftext/pdf-text.js"
        private const val RESULT_HANDLER = "zenPdfTextResult"

        /** Share of the progress bar for reading the pages; the rest is drawing pictures. */
        private const val EXTRACTED = 0.8f
        private const val SAMPLE = 12

        /** A page with this many characters has text; scans often carry a stamp or a page number. */
        private const val SOME_TEXT = 50

        fun pages(spool: File): Sequence<PdfPage> = sequence {
            spool.bufferedReader().use { reader ->
                reader.lineSequence().forEachIndexed { index, line -> yield(page(index, Json.parseToJsonElement(line).jsonObject)) }
            }
        }

        fun page(index: Int, json: JsonObject): PdfPage {
            val picture = json["picture"]?.jsonPrimitive?.booleanOrNull == true
            return PdfPage(
                index = index,
                width = json["width"]?.jsonPrimitive?.floatOrNull ?: 0f,
                height = json["height"]?.jsonPrimitive?.floatOrNull ?: 0f,
                // The little text of a picture page is in the picture.
                runs = if (picture) emptyList() else (json["runs"] as? JsonArray).orEmpty().map { item ->
                    val run = item.jsonArray
                    fun number(i: Int) = run[i].jsonPrimitive.floatOrNull ?: 0f
                    TextRun(number(0), number(1), number(2), number(3), run[4].jsonPrimitive.content)
                },
                picture = picture,
            )
        }

        fun outline(meta: JsonObject): List<PdfOutlineEntry> = (meta["outline"] as? JsonArray).orEmpty().mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            PdfOutlineEntry(
                label = entry["label"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                level = entry["level"]?.jsonPrimitive?.intOrNull ?: 1,
                page = entry["page"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
            )
        }

        private fun identifier(book: Book): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("zenread-pdf-text:${book.fileHash}".encodeToByteArray())
            return "urn:uuid:" + EpubParts.uuidFrom(digest)
        }
    }
}
