package com.zenread.data.tts.offline

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** Unpacks a pack archive (`.tar.bz2`) while it streams in, so it is never stored twice. */
internal object PackArchive {
    /**
     * Extracts the entries under [root]/ from [input] into [target] (which must be empty) and
     * returns the SHA-256 of the raw archive bytes. Entries outside [root], links and anything
     * escaping [target] are skipped, as are [skipped] paths (relative to [root]). [onRead] receives
     * the archive bytes read so far.
     */
    fun extract(
        input: InputStream,
        root: String,
        target: File,
        skipped: List<String> = emptyList(),
        onRead: (Long) -> Unit = {},
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val counting = DigestingStream(input, digest, onRead)
        val base = target.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(counting)).use { tar ->
            var matched = false
            while (true) {
                val entry = tar.nextEntry ?: break
                val relative = relativePath(entry.name, root)
                if (relative == null) {
                    // Pack archives start with their root; a file elsewhere first means another
                    // archive (a wrong pick on import): say so now, not after reading it all.
                    if (!matched && !entry.isDirectory && !isRoot(entry.name, root)) throw ForeignArchive(entry.name)
                    continue
                }
                matched = true
                if (skipped.any { relative == it || relative.startsWith("$it/") }) continue
                if (entry.isSymbolicLink || entry.isLink) continue
                val out = File(base, relative).canonicalFile
                if (!out.path.startsWith(base.path + File.separator)) continue
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { tar.copyTo(it) }
                }
            }
            // Hash the archive's trailing padding too, so the digest covers the whole file.
            counting.drain()
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The archive holds something other than the expected pack root. */
    class ForeignArchive(entry: String) : IOException("Archive entry outside the pack root: $entry")

    private fun isRoot(entryName: String, root: String) = entryName.removePrefix("./").trimEnd('/') == root

    /** Path inside the pack for an archive entry, or null for the root itself and other entries. */
    fun relativePath(entryName: String, root: String): String? {
        val name = entryName.removePrefix("./").trimEnd('/')
        val prefix = "$root/"
        if (!name.startsWith(prefix)) return null
        return name.removePrefix(prefix).takeIf { it.isNotEmpty() }
    }

    private class DigestingStream(
        input: InputStream,
        private val digest: MessageDigest,
        private val onRead: (Long) -> Unit,
    ) : FilterInputStream(input) {
        private var total = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                digest.update(b.toByte())
                count(1)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                digest.update(b, off, n)
                count(n.toLong())
            }
            return n
        }

        override fun skip(n: Long): Long = throw IOException("skip is not supported while hashing")

        fun drain() {
            val buffer = ByteArray(8192)
            while (read(buffer, 0, buffer.size) >= 0) Unit
        }

        private fun count(n: Long) {
            total += n
            onRead(total)
        }
    }
}
