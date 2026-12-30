package com.zenread.data.library.pdftext

import com.zenread.reader.engine.Cfi
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A place in the text version: file and element from 1, and a character in the element's text. */
internal data class PdfTextPlace(val document: Int, val element: Int, val offset: Int) : Comparable<PdfTextPlace> {
    override fun compareTo(other: PdfTextPlace) =
        compareValuesBy(this, other, PdfTextPlace::document, PdfTextPlace::element, PdfTextPlace::offset)
}

/**
 * Which page of the PDF each place of its text version came from, and back (docs/pdf-reflow.md §4).
 * Stored inside the EPUB as [ENTRY], so it goes wherever the book goes.
 */
class PdfPageMap internal constructor(
    /** SHA-256 of the PDF, which is its identity in the library. */
    val pdfHash: String,
    /** Where each page's text begins; null for a page without any. */
    private val places: List<PdfTextPlace?>,
) {
    /** The CFI in the text version of [page] (0-based). */
    fun cfiFor(page: Int): String? {
        // An empty page: what follows it, or at the end what came before.
        val at = page.coerceIn(0, (places.size - 1).coerceAtLeast(0))
        val place = places.drop(at).firstNotNullOfOrNull { it } ?: places.lastOrNull { it != null } ?: return null
        val element = "epubcfi(/6/${place.document * 2}!/4/${place.element * 2}"
        return if (place.offset > 0) "$element/1:${place.offset})" else "$element)"
    }

    /** The page (0-based) shown at [cfi] of the text version. */
    fun pageFor(cfi: String): Int? {
        val match = PLACE.find(Cfi.collapseToStart(cfi)) ?: return null
        val (document, element, offset) = match.destructured
        val place = PdfTextPlace(
            document.toInt() / 2,
            // Odd steps are the white space between two paragraphs.
            ((element.toIntOrNull() ?: 0) + 1) / 2,
            offset.toIntOrNull() ?: 0,
        )
        var best: IndexedValue<PdfTextPlace?>? = null
        for (candidate in places.withIndex()) {
            val value = candidate.value ?: continue
            if (value <= place && (best?.value?.let { it <= value } != false)) best = candidate
        }
        return best?.index ?: places.indexOfFirst { it != null }.takeIf { it >= 0 }
    }

    internal fun toJson(): String =
        json.encodeToString(Stored(VERSION, pdfHash, places.map { it?.run { listOf(document, element, offset) } }))

    @Serializable
    private data class Stored(val version: Int, val pdf: String, val pages: List<List<Int>?>)

    companion object {
        internal const val ENTRY = "META-INF/zenread-pdf.json"
        private const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true }
        private val PLACE = Regex("^epubcfi\\(/6/(\\d+)(?:\\[[^\\]]*])?!/4(?:\\[[^\\]]*])?(?:/(\\d+))?(?:\\[[^\\]]*])?(?:/1:(\\d+))?")
        private val PDF_PAGE = Regex("^epubcfi\\(/6/(\\d+)")

        /** The map in the EPUB [file], or null when it was not made from a PDF. Blocking. */
        fun read(file: File): PdfPageMap? = try {
            ZipFile(file).use { zip ->
                zip.getEntry(ENTRY)?.let { entry -> parse(zip.getInputStream(entry).use { it.readBytes().decodeToString() }) }
            }
        } catch (_: IOException) {
            null
        }

        internal fun parse(text: String): PdfPageMap? {
            val stored = try {
                json.decodeFromString<Stored>(text)
            } catch (_: SerializationException) {
                return null
            }
            if (stored.version != VERSION) return null
            return PdfPageMap(stored.pdf, stored.pages.map { place -> place?.takeIf { it.size == 3 }?.let { PdfTextPlace(it[0], it[1], it[2]) } })
        }

        /** The page (0-based) of a place in a PDF, where every page is a section of its own. */
        fun pdfPage(cfi: String): Int? = PDF_PAGE.find(cfi)?.let { it.groupValues[1].toInt() / 2 - 1 }?.takeIf { it >= 0 }

        fun pdfCfi(page: Int): String = "epubcfi(/6/${(page + 1) * 2})"
    }
}
