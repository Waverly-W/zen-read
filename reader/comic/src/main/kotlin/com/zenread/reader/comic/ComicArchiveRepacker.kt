package com.zenread.reader.comic

import java.io.Closeable
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.zip.CRC32
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

/**
 * An archive read front to back, one file at a time. RAR and 7z are read this way: in a solid
 * archive, reaching an entry means decompressing everything before it.
 */
interface SequentialArchive : Closeable {
    /** The next regular file's name, or null at the end. Directories and links are skipped. */
    fun nextFile(): String?

    /** Copies the bytes of the file [nextFile] returned to [out]; at most once per file. */
    fun copyCurrent(out: OutputStream)
}

/** The archive has an encrypted entry. Comics with a password are not supported. */
class EncryptedArchiveException(name: String) : IOException("Encrypted entry: $name")

/**
 * Turns CBR, CB7 and CBT comics into a CBZ when they are imported (docs/comic-reader.md §4.5), so
 * the comic reader, sync and stats only ever see CBZ.
 *
 * Two steps, so the caller can delete the source between them and peak storage stays at about
 * twice the comic: [extract] copies the pages and ComicInfo.xml into a work directory, [writeCbz]
 * stores them uncompressed in page order. The CBZ depends only on the files' names and bytes
 * (fixed entry times, no extra fields), so the same comic always gives the same file and
 * importing it again is found as a duplicate.
 */
object ComicArchiveRepacker {
    /** Extensions converted at import, lower case, without the dot. */
    val EXTENSIONS: List<String> = listOf("cbr", "cb7", "cbt")

    /** Most bytes [extract] writes before giving up (archive bombs). */
    const val MAX_EXTRACTED_BYTES: Long = 4L * 1024 * 1024 * 1024

    /** [extract] stops when less than this is left on the work directory's volume. */
    const val MIN_FREE_BYTES: Long = 64L * 1024 * 1024

    fun isRepackable(fileName: String): Boolean =
        fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT) in EXTENSIONS

    /** What [extract] kept; [close] deletes the work directory. */
    class Extracted internal constructor(
        private val dir: File,
        internal val files: Map<String, File>,
        /** Page names in reading order ([ComicPageOrder.pageNames]). */
        val pages: List<String>,
        /** The ComicInfo.xml that is carried over, if any. */
        val comicInfo: String?,
    ) : Closeable {
        override fun close() {
            dir.deleteRecursively()
        }
    }

    /**
     * Reads [archive] to the end and copies its pages (and the shallowest ComicInfo.xml, the one
     * [ZipComicSource] would read) into [workDir], which must not exist yet. Other files are
     * skipped. With duplicate names the last entry wins, as in [ZipComicSource].
     *
     * Throws [IOException] when there are no pages, an entry is encrypted
     * ([EncryptedArchiveException]), more than [maxBytes] would be written or storage runs low.
     */
    fun extract(archive: SequentialArchive, workDir: File, maxBytes: Long = MAX_EXTRACTED_BYTES): Extracted {
        if (!workDir.mkdirs()) throw IOException("Cannot create ${workDir.path}")
        try {
            val files = LinkedHashMap<String, File>()
            val budget = Budget(workDir, maxBytes)
            var index = 0
            while (true) {
                val raw = archive.nextFile() ?: break
                val name = normalizeName(raw) ?: continue
                if (!isPage(name) && !isComicInfo(name)) continue
                val target = File(workDir, (index++).toString())
                target.outputStream().buffered().use { out -> archive.copyCurrent(BudgetStream(out, budget)) }
                files.put(name, target)?.delete()
            }
            val pages = ComicPageOrder.pageNames(files.keys.toList())
            if (pages.isEmpty()) throw IOException("No pages in the archive")
            val comicInfo = files.keys.filter(::isComicInfo).minByOrNull { it.split('/').size }
            // Only what goes into the CBZ stays on disk.
            val kept = pages + listOfNotNull(comicInfo)
            files.keys.filter { it !in kept }.forEach { files.remove(it)?.delete() }
            return Extracted(workDir, files, pages, comicInfo)
        } catch (e: Throwable) {
            workDir.deleteRecursively()
            throw e
        }
    }

    /**
     * Writes [extracted] to [out] as a CBZ: ComicInfo.xml first, then the pages in reading order,
     * all stored (pages are already compressed images), UTF-8 names, fixed times. [out] is
     * finished but not closed.
     */
    fun writeCbz(extracted: Extracted, out: OutputStream) {
        val zip = ZipArchiveOutputStream(NonClosing(out))
        zip.setEncoding("UTF-8")
        zip.setUseLanguageEncodingFlag(true)
        zip.setUseZip64(Zip64Mode.AsNeeded)
        zip.setMethod(ZipArchiveEntry.STORED)
        val time = fixedTime()
        val buffer = ByteArray(BUFFER_SIZE)
        for (name in listOfNotNull(extracted.comicInfo) + extracted.pages) {
            val file = extracted.files.getValue(name)
            val entry = ZipArchiveEntry(name).apply {
                method = ZipArchiveEntry.STORED
                size = file.length()
                compressedSize = size
                crc = crc32(file, buffer)
                setTime(time)
            }
            zip.putArchiveEntry(entry)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    zip.write(buffer, 0, n)
                }
            }
            zip.closeArchiveEntry()
        }
        zip.finish()
        zip.close()
    }

    /**
     * `/`-separated, without leading slashes, empty or `.` segments; null for names with `..`
     * (never a page in a real comic). RAR names written on Windows may use `\`.
     */
    internal fun normalizeName(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun isPage(name: String) =
        !ComicPageOrder.isJunk(name) && ComicPageOrder.extensionOf(name) in ComicPageOrder.IMAGE_EXTENSIONS

    private fun isComicInfo(name: String) =
        !ComicPageOrder.isJunk(name) && name.substringAfterLast('/').lowercase(Locale.ROOT) == "comicinfo.xml"

    /**
     * 2000-01-01 00:00 local time. ZIP stores local DOS times, so a fixed local time gives the
     * same bytes in every time zone; an in-range DOS time also keeps commons-compress from adding
     * extended-timestamp extra fields.
     */
    private fun fixedTime(): Long = GregorianCalendar(2000, Calendar.JANUARY, 1).timeInMillis

    private fun crc32(file: File, buffer: ByteArray): Long {
        val crc = CRC32()
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                crc.update(buffer, 0, n)
            }
        }
        return crc.value
    }

    private const val BUFFER_SIZE = 64 * 1024

    /** Checked every this many bytes against [MIN_FREE_BYTES]. */
    private const val SPACE_CHECK_INTERVAL = 16L * 1024 * 1024

    private class Budget(private val dir: File, private val maxBytes: Long) {
        private var written = 0L
        private var nextCheck = 0L

        fun add(n: Int) {
            written += n
            if (written > maxBytes) throw IOException("Archive expands to more than $maxBytes bytes")
            if (written >= nextCheck) {
                if (dir.usableSpace < MIN_FREE_BYTES) throw IOException("Not enough storage to convert the comic")
                nextCheck = written + SPACE_CHECK_INTERVAL
            }
        }
    }

    private class BudgetStream(out: OutputStream, private val budget: Budget) : FilterOutputStream(out) {
        override fun write(b: Int) {
            budget.add(1)
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            budget.add(len)
            out.write(b, off, len)
        }
    }

    private class NonClosing(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

        override fun close() = flush()
    }
}
