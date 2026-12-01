package com.zenread.reader.comic

import java.io.File
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZipComicSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val comicInfo = """
        <ComicInfo><Series>S</Series><Manga>YesAndRightToLeft</Manga>
        <Pages><Page Image="0" Type="FrontCover"/></Pages></ComicInfo>
    """.trimIndent().toByteArray()

    private fun bytes(name: String) = "page:$name".toByteArray()

    private fun zip(
        entries: List<Pair<String, ByteArray>>,
        configure: ZipArchiveOutputStream.() -> Unit = {},
        method: Int = ZipArchiveEntry.DEFLATED,
    ): File {
        val file = tmp.newFile()
        ZipArchiveOutputStream(file).use { out ->
            out.configure()
            for ((name, data) in entries) {
                out.putArchiveEntry(ZipArchiveEntry(name).apply { this.method = method })
                out.write(data)
                out.closeArchiveEntry()
            }
        }
        return file
    }

    /**
     * A read on an interrupted thread (a page decode Coil cancelled) must not close the archive:
     * with a FileChannel every later page failed with ClosedChannelException.
     */
    @Test
    fun interruptedReadKeepsArchiveOpen() = runBlocking {
        val names = listOf("01.jpg", "02.jpg", "03.jpg")
        val file = zip(names.map { it to ByteArray(256 * 1024) { i -> (i % 251).toByte() } }, method = ZipArchiveEntry.STORED)
        ZipComicSource(file, tmp.newFolder()).use { source ->
            val pages = source.pages
            // Like Coil: the stream from open() is read on a decode thread that gets interrupted.
            val stream = source.open(pages[0])
            val reader = Thread {
                Thread.currentThread().interrupt()
                runCatching { stream.use { it.readBytes() } }
            }
            reader.start()
            reader.join()
            assertEquals(256 * 1024, source.read(pages[1]) { it.readBytes() }.size)
            assertEquals(256 * 1024, source.read(pages[2]) { it.readBytes() }.size)
        }
    }

    @Test
    fun pagesJunkAndComicInfo() = runBlocking {
        val names = listOf("第2话/01.jpg", "第10话/01.jpg", "第1话/02.JPG", "第1话/01.jpg", "__MACOSX/第1话/._01.jpg", ".DS_Store", "notes.txt")
        val file = zip(names.map { it to bytes(it) } + ("ComicInfo.xml" to comicInfo))
        ZipComicSource(file, tmp.newFolder()).use { source ->
            assertEquals(
                listOf("第1话/01.jpg", "第1话/02.JPG", "第2话/01.jpg", "第10话/01.jpg"),
                source.pages.map { it.name },
            )
            assertEquals((0..3).toList(), source.pages.map { it.index })
            assertEquals(bytes("第1话/01.jpg").size.toLong(), source.pages[0].size)
            assertEquals("S", source.comicInfo?.series)
            assertTrue(source.comicInfo!!.rightToLeft)
            assertEquals(listOf(ComicInfoPage(0, "FrontCover")), source.comicInfo!!.pages)
            assertEquals(
                listOf("__MACOSX/第1话/._01.jpg", "第10话/01.jpg", "第1话/01.jpg", "第2话/01.jpg"),
                source.legacyPageNames,
            )
            for (page in source.pages) {
                assertArrayEquals(bytes(page.name), source.open(page).use { it.readBytes() })
                assertArrayEquals(bytes(page.name), source.read(page) { it.readBytes() })
            }
            // Old location: page 1 of the old order was 第10话/01.jpg.
            assertEquals(ComicLocation(3, "第10话/01.jpg"), source.resolve("epubcfi(/6/4)"))
            assertEquals("epubcfi(/6/2[第1话/01.jpg])", source.locationOf(0))
        }
    }

    @Test
    fun gbkNamesWithoutUtf8Flag() = runBlocking {
        val names = listOf("第01话/002.jpg", "第01话/001.jpg", "封面.png")
        val file = zip(names.map { it to bytes(it) }, configure = {
            setEncoding("GBK")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.NEVER)
            setFallbackToUTF8(false)
        })
        ZipComicSource(file, tmp.newFolder()).use { source ->
            assertEquals(listOf("封面.png", "第01话/001.jpg", "第01话/002.jpg").sorted(), source.entryNames.sorted())
            assertEquals(3, source.pages.size)
            val page = source.pages.first { it.name == "第01话/001.jpg" }
            assertArrayEquals(bytes("第01话/001.jpg"), source.read(page) { it.readBytes() })
        }
    }

    @Test
    fun legacyOrderUsesZipJsCp437Names() = runBlocking {
        // GBK: 甲 BC D7, 乙 D2 D2, 丙 B1 FB (none valid UTF-8). zip.js (0.6.x) saw ╝╫, ╥╥, ▒√, so
        // 0.6.x's `.sort()` gave 甲, 乙, 丙; sorting the GBK names would give 丙, 乙, 甲.
        val names = listOf("甲/1.jpg", "乙/1.jpg", "丙/1.jpg", "甲/2.JPG")
        val file = zip(names.map { it to bytes(it) }, configure = {
            setEncoding("GBK")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.NEVER)
            setFallbackToUTF8(false)
        })
        ZipComicSource(file, tmp.newFolder()).use { source ->
            assertEquals(names, source.entryNames)
            assertEquals(listOf("╝╫/1.jpg", "╥╥/1.jpg", "▒√/1.jpg", "╝╫/2.JPG"), source.legacyEntryNames)
            // .JPG was not a page in 0.6.x (case-sensitive filter).
            assertEquals(listOf("甲/1.jpg", "乙/1.jpg", "丙/1.jpg"), source.legacyPageNames)
            assertEquals(listOf("丙/1.jpg", "乙/1.jpg", "甲/1.jpg", "甲/2.JPG"), source.pages.map { it.name })
            // 0.6.x page N = legacy order N; the same files the WebView reader resolves to
            // (checked in headless Chrome against comic-book.js with the same archive).
            assertEquals(ComicLocation(2, "甲/1.jpg"), source.resolve("epubcfi(/6/2)"))
            assertEquals(ComicLocation(1, "乙/1.jpg"), source.resolve("epubcfi(/6/4)"))
            assertEquals(ComicLocation(0, "丙/1.jpg"), source.resolve("epubcfi(/6/6)"))
            // Named locations are unaffected.
            assertEquals(ComicLocation(3, "甲/2.JPG"), source.resolve("epubcfi(/6/4[甲/2.JPG])"))
        }
    }

    @Test
    fun legacyNamesOfUtf8Entries() {
        // Flagged UTF-8 and the Unicode path field: zip.js used the UTF-8 name too.
        val flagged = zip(listOf("漫画/1.jpg" to bytes("a")))
        ZipComicSource(flagged, tmp.newFolder()).use { assertEquals(listOf("漫画/1.jpg"), it.legacyEntryNames) }
        val extra = zip(listOf("漫画/1.jpg" to bytes("a")), configure = {
            setEncoding("Cp437")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.ALWAYS)
        })
        ZipComicSource(extra, tmp.newFolder()).use { assertEquals(listOf("漫画/1.jpg"), it.legacyEntryNames) }
        // UTF-8 bytes without the flag: zip.js showed them as CP437 (E6 BC AB → µ╝½).
        val noFlag = zip(listOf("漫/1.jpg" to bytes("a")), configure = {
            setEncoding("UTF-8")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.NEVER)
        })
        ZipComicSource(noFlag, tmp.newFolder()).use { source ->
            assertEquals(listOf("漫/1.jpg"), source.entryNames)
            assertEquals(listOf("µ╝½/1.jpg"), source.legacyEntryNames)
        }
    }

    @Test
    fun utf8NamesWithoutFlagAndUnicodeExtraField() {
        val noFlag = zip(listOf("漫画/1.jpg" to bytes("a")), configure = {
            setEncoding("UTF-8")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.NEVER)
        })
        ZipComicSource(noFlag, tmp.newFolder()).use { assertEquals(listOf("漫画/1.jpg"), it.entryNames) }
        // CP437 raw name that cannot encode the characters; the Info-ZIP Unicode path field holds them.
        val extra = zip(listOf("漫画/1.jpg" to bytes("a")), configure = {
            setEncoding("Cp437")
            setUseLanguageEncodingFlag(false)
            setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.ALWAYS)
        })
        ZipComicSource(extra, tmp.newFolder()).use { assertEquals(listOf("漫画/1.jpg"), it.entryNames) }
    }

    @Test
    fun zip64AndStored() = runBlocking {
        val names = listOf("2.png", "10.png", "1.png")
        val file = zip(names.map { it to bytes(it) }, configure = { setUseZip64(Zip64Mode.Always) }, method = ZipArchiveEntry.STORED)
        ZipComicSource(file, tmp.newFolder()).use { source ->
            assertEquals(listOf("1.png", "2.png", "10.png"), source.pages.map { it.name })
            assertArrayEquals(bytes("10.png"), source.read(source.pages[2]) { it.readBytes() })
        }
    }

    @Test
    fun comicInfoRules() {
        val nested = zip(
            listOf(
                "a/b/ComicInfo.xml" to "<ComicInfo><Title>deep</Title></ComicInfo>".toByteArray(),
                "a/comicinfo.XML" to "<ComicInfo><Title>shallow</Title></ComicInfo>".toByteArray(),
                "__MACOSX/ComicInfo.xml" to "<ComicInfo><Title>junk</Title></ComicInfo>".toByteArray(),
                "1.jpg" to bytes("1"),
            ),
        )
        ZipComicSource(nested, tmp.newFolder()).use { assertEquals("shallow", it.comicInfo?.title) }

        val broken = zip(listOf("ComicInfo.xml" to "<ComicInfo><Title>".toByteArray(), "1.jpg" to bytes("1")))
        ZipComicSource(broken, tmp.newFolder()).use {
            assertNull(it.comicInfo)
            assertEquals(1, it.pages.size)
        }

        val padding = " ".repeat(ComicInfoParser.MAX_SIZE.toInt())
        val huge = zip(listOf("ComicInfo.xml" to "<ComicInfo><Title>x</Title>$padding</ComicInfo>".toByteArray()))
        ZipComicSource(huge, tmp.newFolder()).use { assertNull(it.comicInfo) }
    }

    @Test
    fun fileExtractsOnceAndCloseDeletes() = runBlocking {
        val file = zip(listOf("b/2.JPG" to bytes("b/2.JPG"), "b/1.webp" to bytes("b/1.webp")))
        val cache = tmp.newFolder()
        val source = ZipComicSource(file, cache, key = "book")
        val first = source.file(source.pages[0])
        assertEquals(File(cache, "comic/book/0.webp"), first)
        assertArrayEquals(bytes("b/1.webp"), first.readBytes())
        assertSame(first, source.file(source.pages[0]))
        val second = source.file(source.pages[1])
        assertEquals(File(cache, "comic/book/1.jpg"), second)
        // Concurrent requests for one page all get the same file.
        val all = (1..8).map { async { source.file(source.pages[1]) } }.awaitAll()
        assertTrue(all.all { it == second })
        File(cache, "comic/book/pages.json").writeText("{}")
        source.close()
        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(File(cache, "comic/book/pages.json").exists())
    }

    @Test
    fun parallelReads() = runBlocking {
        val names = (1..40).map { "p$it.png" }
        val file = zip(names.map { it to ByteArray(20_000) { i -> (i * it.length).toByte() } + bytes(it) })
        ZipComicSource(file, tmp.newFolder()).use { source ->
            val read = source.pages.map { page -> async { page.name to source.read(page) { it.readBytes() } } }.awaitAll()
            for ((name, data) in read) assertArrayEquals(bytes(name), data.copyOfRange(20_000, data.size))
        }
    }

    @Test(expected = IOException::class)
    fun notAZip() {
        ZipComicSource(tmp.newFile().apply { writeText("not a zip") }, tmp.newFolder())
    }

    @Test
    fun defaultKeyIsStable() {
        val file = tmp.newFile().apply { writeText("x") }
        assertEquals(ZipComicSource.defaultKey(file), ZipComicSource.defaultKey(file))
        assertEquals(16, ZipComicSource.defaultKey(file).length)
    }

    @Test
    fun memorySource() = runBlocking {
        val source = MemoryComicSource(
            linkedMapOf("10.jpg" to bytes("10"), "2.jpg" to bytes("2"), "ComicInfo.xml" to comicInfo),
        )
        assertEquals(listOf("2.jpg", "10.jpg"), source.pages.map { it.name })
        assertEquals("S", source.comicInfo?.series)
        assertArrayEquals(bytes("10"), source.read(source.pages[1]) { it.readBytes() })
        assertEquals(listOf("10.jpg", "2.jpg"), source.legacyPageNames)
    }
}
