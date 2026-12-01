package com.zenread.reader.comic

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

/**
 * A read-only [SeekableByteChannel] over [file] that survives thread interrupts.
 *
 * A [java.nio.channels.FileChannel] is an `InterruptibleChannel`: interrupting a thread while it
 * reads closes the channel for every reader. Coil decodes inside `runInterruptible`, so a page
 * request cancelled mid-decode (a quick page turn) closed the whole CBZ, and every later page
 * failed with `ClosedChannelException` until the book was reopened. [RandomAccessFile] reads are
 * not interruptible, so a cancelled decode only ends its own read.
 */
internal class UninterruptibleFileChannel(file: File) : SeekableByteChannel {
    private val raf = RandomAccessFile(file, "r")
    private var position = 0L
    @Volatile private var open = true

    @Synchronized
    override fun read(dst: ByteBuffer): Int {
        ensureOpen()
        if (!dst.hasRemaining()) return 0
        raf.seek(position)
        val n = if (dst.hasArray()) {
            raf.read(dst.array(), dst.arrayOffset() + dst.position(), dst.remaining()).also {
                if (it > 0) dst.position(dst.position() + it)
            }
        } else {
            val buffer = ByteArray(minOf(dst.remaining(), BUFFER_SIZE))
            raf.read(buffer).also { if (it > 0) dst.put(buffer, 0, it) }
        }
        if (n > 0) position += n
        return n
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    @Synchronized
    override fun position(): Long {
        ensureOpen()
        return position
    }

    @Synchronized
    override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        require(newPosition >= 0) { "Negative position" }
        position = newPosition
        return this
    }

    @Synchronized
    override fun size(): Long {
        ensureOpen()
        return raf.length()
    }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun isOpen(): Boolean = open

    @Synchronized
    override fun close() {
        if (!open) return
        open = false
        raf.close()
    }

    private fun ensureOpen() {
        if (!open) throw ClosedChannelException()
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
