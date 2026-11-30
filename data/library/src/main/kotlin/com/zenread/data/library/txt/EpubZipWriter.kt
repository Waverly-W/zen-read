package com.zenread.data.library.txt

import java.io.OutputStream
import java.io.Writer
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes an EPUB container whose bytes depend only on what is written to it:
 * entries keep the order they are written in, every entry has the same fixed
 * timestamp, no extra fields, and a fixed compression level. `mimetype` must be
 * the first entry, stored uncompressed, as the OCF spec requires.
 *
 * [finish] completes the archive but leaves [out] open; the caller owns it.
 */
internal class EpubZipWriter(out: OutputStream) {
    private val zip = ZipOutputStream(out).apply { setLevel(COMPRESSION_LEVEL) }
    private val text: Writer = zip.writer(Charsets.UTF_8).buffered(BUFFER_SIZE)

    // ZipEntry converts to DOS time in the default time zone, so the instant is
    // computed in that zone too; the stored fields are then the same everywhere.
    private val fixedTime = GregorianCalendar(2000, Calendar.JANUARY, 1, 12, 0, 0).timeInMillis

    fun writeMimetype() {
        val bytes = MIMETYPE.toByteArray(Charsets.US_ASCII)
        val entry = ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            crc = CRC32().apply { update(bytes) }.value
            time = fixedTime
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    fun begin(name: String) {
        zip.putNextEntry(ZipEntry(name).apply { time = fixedTime })
    }

    fun write(chars: CharSequence) {
        text.append(chars)
    }

    fun end() {
        text.flush()
        zip.closeEntry()
    }

    fun entry(name: String, content: String) {
        begin(name)
        write(content)
        end()
    }

    fun finish() {
        text.flush()
        zip.finish()
        zip.flush()
    }

    private companion object {
        const val MIMETYPE = "application/epub+zip"
        const val COMPRESSION_LEVEL = 6
        const val BUFFER_SIZE = 32 * 1024
    }
}
