package com.zenread.data.library.export

import com.zenread.core.model.BookFormat

/** What a book can be exported as (docs/book-export.md §1). */
enum class ExportFormat {
    /** The file as imported, unchanged. */
    ORIGINAL,

    /** Converted to EPUB (MOBI / AZW3 / FB2). EPUB books use [ORIGINAL]. */
    EPUB,

    /** The text only, UTF-8. */
    TXT,
}

/** The file to write: its name and the MIME type to give the system's save dialog. */
data class ExportTarget(val fileName: String, val mimeType: String)

object BookExports {
    /** The choices for a book of [format], in the order they are offered. */
    fun formatsFor(format: BookFormat): List<ExportFormat> = when (format) {
        BookFormat.EPUB -> listOf(ExportFormat.ORIGINAL, ExportFormat.TXT)
        BookFormat.MOBI, BookFormat.FB2 -> listOf(ExportFormat.ORIGINAL, ExportFormat.EPUB, ExportFormat.TXT)
        BookFormat.PDF -> listOf(ExportFormat.ORIGINAL, ExportFormat.TXT)
        BookFormat.CBZ -> listOf(ExportFormat.ORIGINAL)
    }

    /**
     * The extension of the stored file of [format]. Files are stored under the format's first
     * extension, so it is read back from the bytes: a KF8-only MOBI is an AZW3, a zipped FB2
     * is an FBZ. [head] is the start of the file (at least [HEAD_BYTES] bytes when it has them).
     */
    fun originalExtension(format: BookFormat, head: ByteArray): String = when (format) {
        BookFormat.MOBI -> if (mobiVersion(head) == 8) "azw3" else "mobi"
        BookFormat.FB2 -> if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) "fbz" else "fb2"
        else -> format.primaryExtension
    }

    /** How much of the file [originalExtension] needs. */
    const val HEAD_BYTES = 64 * 1024

    /** `Title - Author.ext`, without characters file systems refuse, at most 120 characters before the extension. */
    fun fileName(title: String, author: String, extension: String): String {
        val base = listOf(title, author).map(::clean).filter { it.isNotEmpty() }.distinct().joinToString(" - ")
            .ifEmpty { "book" }
        val cut = if (base.length > MAX_NAME) base.take(MAX_NAME).trimEnd(' ', '.', '-') else base
        return "$cut.$extension"
    }

    fun mimeType(extension: String): String = when (extension) {
        "epub" -> "application/epub+zip"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        // Types the system does not map to an extension: some save dialogs would then append
        // one of their own (".bin"), so these go as plain bytes.
        else -> "application/octet-stream"
    }

    fun target(title: String, author: String, extension: String) =
        ExportTarget(fileName(title, author, extension), mimeType(extension))

    /** The MOBI header's file version: 8 for KF8 only (AZW3), 6 or lower for MOBI 6 and joint files; null if not a MOBI. */
    internal fun mobiVersion(head: ByteArray): Int? {
        if (head.size < 80 || String(head, 60, 8, Charsets.US_ASCII) != "BOOKMOBI") return null
        val record0 = int(head, 78) ?: return null
        val mobi = record0 + 16
        if (mobi + 40 > head.size || String(head, mobi, 4, Charsets.US_ASCII) != "MOBI") return null
        return int(head, mobi + 20)
    }

    private fun int(bytes: ByteArray, at: Int): Int? {
        if (at < 0 || at + 4 > bytes.size) return null
        return (bytes[at].toInt() and 0xFF shl 24) or (bytes[at + 1].toInt() and 0xFF shl 16) or
            (bytes[at + 2].toInt() and 0xFF shl 8) or (bytes[at + 3].toInt() and 0xFF)
    }

    private fun clean(text: String): String = text
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.')

    private const val MAX_NAME = 120
}
