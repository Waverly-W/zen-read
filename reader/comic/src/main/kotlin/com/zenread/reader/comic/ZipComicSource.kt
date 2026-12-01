package com.zenread.reader.comic

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile

/**
 * A CBZ read through its central directory (docs/comic-reader.md §4.2). Opening reads the
 * directory and ComicInfo.xml, so construct it off the main thread; it throws
 * [IOException] when [file] is not a readable ZIP.
 *
 * Extracted pages ([file]) go to `cacheDir/comic/<key>/<index>.<ext>` (§5.2): pass the app's
 * cache directory and the book's SHA-256 as [key]. [close] deletes them again.
 */
class ZipComicSource(
    file: File,
    private val cacheDir: File,
    private val key: String = defaultKey(file),
) : ComicSource {
    // Not setFile: that reads through an interruptible FileChannel (see UninterruptibleFileChannel).
    private val zip: ZipFile = UninterruptibleFileChannel(file).let { channel ->
        try {
            ZipFile.builder().setSeekableByteChannel(channel).get()
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
    }

    /** Every entry name in central directory order, decoded as described in [decodeName]. */
    val entryNames: List<String>

    /** The entries in central directory order. */
    private val archiveEntries: List<ZipArchiveEntry>

    /**
     * [entryNames] as Zen Read 0.6.x's WebView reader saw them ([legacyName]). Lazy: only
     * locations saved before 0.7 need it, so most opens skip the second decode and sort.
     */
    internal val legacyEntryNames: List<String> by lazy { archiveEntries.map { legacyName(it) } }

    // Like zip.js in the WebView reader: with duplicate names the last entry wins.
    private val entries = HashMap<String, ZipArchiveEntry>()

    override val pages: List<ComicPage>
    override val legacyPageNames: List<String> by lazy {
        ComicPageOrder.legacyPageNames(entryNames, legacyEntryNames)
    }
    override val comicInfo: ComicInfo?

    /** Reads of this book: two at a time, which also bounds decode memory (§4.2). */
    val readDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)

    private val extracted = ConcurrentHashMap<Int, File>()
    private val extractLocks = ConcurrentHashMap<Int, Mutex>()

    init {
        try {
            val names = ArrayList<String>()
            val all = ArrayList<ZipArchiveEntry>()
            for (entry in zip.entries) {
                val name = decodeName(entry)
                names += name
                all += entry
                entries[name] = entry
            }
            entryNames = names
            archiveEntries = all
            pages = ComicPageOrder.pageNames(names).mapIndexed { index, name ->
                ComicPage(index, name, entries.getValue(name).size.coerceAtLeast(0))
            }
            comicInfo = readComicInfo(names)
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }

    override suspend fun open(page: ComicPage): InputStream = withContext(readDispatcher) { stream(page) }

    override suspend fun <T> read(page: ComicPage, block: (InputStream) -> T): T =
        withContext(readDispatcher) { stream(page).use(block) }

    override suspend fun file(page: ComicPage): File {
        extracted[page.index]?.let { return it }
        val lock = extractLocks.getOrPut(page.index) { Mutex() }
        return lock.withLock {
            extracted[page.index] ?: withContext(readDispatcher) {
                val dir = ComicPageSizes.bookCacheDir(cacheDir, key).apply { mkdirs() }
                val ext = ComicPageOrder.extensionOf(page.name).ifEmpty { ".img" }
                val target = File(dir, "${page.index}$ext")
                // Always written afresh once per session: a file left by an older page order
                // (or a crash) may hold another page under the same index.
                val temp = File(dir, "${page.index}$ext.tmp")
                stream(page).use { input -> temp.outputStream().use { input.copyTo(it) } }
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw IOException("Cannot write ${target.path}")
                }
                target
            }.also { extracted[page.index] = it }
        }
    }

    /** Closes the archive and deletes the pages [file] extracted (not the rest of the cache). */
    override fun close() {
        zip.close()
        extracted.values.forEach { it.delete() }
        extracted.clear()
    }

    private fun stream(page: ComicPage): InputStream {
        val entry = entries[page.name] ?: throw IOException("No entry ${page.name}")
        // zstd and XZ would need libraries the app does not ship (consumer-rules.pro): reading
        // such an entry would throw NoClassDefFoundError, which callers do not catch.
        if (entry.method in UNSUPPORTED_METHODS) throw IOException("Unsupported compression ${entry.method}: ${page.name}")
        return zip.getInputStream(entry) ?: throw IOException("Cannot read ${page.name}")
    }

    /** The shallowest non-junk ComicInfo.xml, at most 1 MB; any failure means none. */
    private fun readComicInfo(names: List<String>): ComicInfo? {
        val name = names
            .filter { !ComicPageOrder.isJunk(it) && it.substringAfterLast('/').lowercase() == "comicinfo.xml" }
            .minByOrNull { it.split('/').size } ?: return null
        val entry = entries.getValue(name)
        if (entry.size !in 0..ComicInfoParser.MAX_SIZE || entry.method in UNSUPPORTED_METHODS) return null
        return try {
            val bytes = zip.getInputStream(entry).use { readAtMost(it, ComicInfoParser.MAX_SIZE.toInt() + 1) }
            if (bytes.size > ComicInfoParser.MAX_SIZE) null else ComicInfoParser.parse(bytes)
        } catch (e: Exception) {
            // Optional metadata: a broken ComicInfo.xml must not stop the comic opening.
            null
        }
    }

    /** Up to [limit] bytes ([InputStream.readNBytes] needs API 33). */
    private fun readAtMost(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private val GB18030: Charset = Charset.forName("GB18030")

        /** ZIP methods 93 (zstd) and 95 (XZ); see [stream]. */
        private val UNSUPPORTED_METHODS = setOf(93, 95)

        /**
         * Entry names: UTF-8 when the entry says so (language encoding flag or an Info-ZIP
         * Unicode path field); otherwise strict UTF-8 if the bytes are valid UTF-8, else
         * GB18030 — Chinese CBZs packed on Windows carry GBK names without the flag.
         */
        internal fun decodeName(entry: ZipArchiveEntry): String {
            if (entry.generalPurposeBit.usesUTF8ForNames() ||
                entry.nameSource == ZipArchiveEntry.NameSource.UNICODE_EXTRA_FIELD
            ) {
                return entry.name
            }
            val raw = entry.rawName ?: return entry.name
            return decodeRawName(raw)
        }

        /** A name without any encoding marker: strict UTF-8 if the bytes are valid, else GB18030. */
        internal fun decodeRawName(raw: ByteArray): String = strictUtf8(raw) ?: String(raw, GB18030)

        /**
         * The name zip.js gave the entry in the WebView reader of 0.6.x, whose page order old
         * locations use (§9.1): UTF-8 under the same conditions as [decodeName] (zip.js checks
         * the flag and the Unicode path field the same way), otherwise CP437 with zip.js's own
         * table ([ZipJsCp437]) — not the GB18030 / UTF-8 guess, which sorts differently.
         */
        internal fun legacyName(entry: ZipArchiveEntry): String {
            if (entry.generalPurposeBit.usesUTF8ForNames() ||
                entry.nameSource == ZipArchiveEntry.NameSource.UNICODE_EXTRA_FIELD
            ) {
                return entry.name
            }
            val raw = entry.rawName ?: return entry.name
            return ZipJsCp437.decode(raw)
        }

        private fun strictUtf8(bytes: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            null
        }

        /** A stable cache key for a file that has no content hash at hand: path, size and time. */
        fun defaultKey(file: File): String {
            val digest = MessageDigest.getInstance("SHA-1")
                .digest("${file.absolutePath}:${file.length()}:${file.lastModified()}".toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }
    }
}
