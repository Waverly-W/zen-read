package com.zenread.reader.comic

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException

/**
 * RAR (4 and 5), 7z, tar and ZIP read through libarchive, for [ComicArchiveRepacker]. ZIP is
 * included because many `.cbr` files are really ZIPs. Throws [IOException] when [file] is not an
 * archive in one of these formats. Not thread-safe.
 */
class LibarchiveArchive(file: File) : SequentialArchive {
    private val fd: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val archive: Long
    private var entry = 0L
    private var entryName = ""
    private val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
    private val chunk = ByteArray(BUFFER_SIZE)

    init {
        var handle = 0L
        try {
            handle = Archive.readNew()
            Archive.setCharset(handle, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(handle)
            Archive.readSupportFormatRar(handle)
            Archive.readSupportFormatRar5(handle)
            Archive.readSupportFormat7zip(handle)
            Archive.readSupportFormatTar(handle)
            Archive.readSupportFormatZip(handle)
            // A regular file: libarchive can seek in it, which 7z needs (its index is at the end).
            Archive.readOpenFd(handle, fd.fd, BUFFER_SIZE.toLong())
        } catch (e: Throwable) {
            if (handle != 0L) runCatching { Archive.readFree(handle) }
            fd.close()
            throw e
        }
        archive = handle
    }

    override fun nextFile(): String? {
        while (true) {
            val next = Archive.readNextHeader(archive)
            if (next == 0L) {
                entry = 0L
                return null
            }
            if (ArchiveEntry.filetype(next) != ArchiveEntry.AE_IFREG) continue
            entry = next
            // RAR5 and 7z store Unicode names; old RAR4 names may be in the packer's code page,
            // which for Chinese comics is GBK, as in ZIP.
            entryName = ArchiveEntry.pathnameUtf8(next)
                ?: ArchiveEntry.pathname(next)?.let(ZipComicSource::decodeRawName)
                ?: continue
            return entryName
        }
    }

    override fun copyCurrent(out: OutputStream) {
        check(entry != 0L) { "No current entry" }
        if (ArchiveEntry.isEncrypted(entry)) throw EncryptedArchiveException(entryName)
        try {
            while (true) {
                buffer.clear()
                Archive.readData(archive, buffer)
                buffer.flip()
                val n = buffer.remaining()
                if (n == 0) break
                buffer.get(chunk, 0, n)
                out.write(chunk, 0, n)
            }
        } catch (e: ArchiveException) {
            // libarchive reports a missing or wrong password only when the data is read.
            if (Archive.readHasEncryptedEntries(archive) > 0) throw EncryptedArchiveException(entryName)
            throw e
        }
    }

    override fun close() {
        try {
            Archive.readFree(archive)
        } finally {
            fd.close()
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
