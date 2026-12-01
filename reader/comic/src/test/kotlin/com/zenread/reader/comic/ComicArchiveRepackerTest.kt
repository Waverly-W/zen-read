package com.zenread.reader.comic

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.TimeZone
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComicArchiveRepackerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Entries in archive order; [encrypted] names throw when read. */
    private class FakeArchive(
        private val entries: List<Pair<String, ByteArray>>,
        private val encrypted: Set<String> = emptySet(),
    ) : SequentialArchive {
        private var index = -1
        val read = mutableListOf<String>()
        var closed = false

        override fun nextFile(): String? = entries.getOrNull(++index)?.first

        override fun copyCurrent(out: OutputStream) {
            val (name, bytes) = entries[index]
            if (name in encrypted) throw EncryptedArchiveException(name)
            read += name
            out.write(bytes)
        }

        override fun close() {
            closed = true
        }
    }

    private fun bytes(name: String) = "page:$name".toByteArray()

    private val comicInfo = "<ComicInfo><Title>T</Title><Manga>YesAndRightToLeft</Manga></ComicInfo>".toByteArray()

    private fun repack(entries: List<Pair<String, ByteArray>>): ByteArray {
        val workDir = File(tmp.root, "work-${System.nanoTime()}")
        val out = ByteArrayOutputStream()
        ComicArchiveRepacker.extract(FakeArchive(entries), workDir).use { ComicArchiveRepacker.writeCbz(it, out) }
        assertFalse("work directory removed", workDir.exists())
        return out.toByteArray()
    }

    private fun open(cbz: ByteArray): ZipComicSource {
        val file = tmp.newFile().apply { writeBytes(cbz) }
        return ZipComicSource(file, tmp.newFolder())
    }

    @Test
    fun keepsPagesAndComicInfoInReadingOrder() {
        val cbz = repack(
            listOf(
                "Vol 1\\10.jpg" to bytes("10"),
                "Vol 1/2.JPG" to bytes("2"),
                "./Vol 1/1.png" to bytes("1"),
                "readme.txt" to "x".toByteArray(),
                "__MACOSX/Vol 1/._1.png" to "junk".toByteArray(),
                "Vol 1/.hidden.jpg" to "junk".toByteArray(),
                "Vol 1/ComicInfo.xml" to "<ComicInfo><Title>deeper</Title></ComicInfo>".toByteArray(),
                "ComicInfo.xml" to comicInfo,
            ),
        )
        open(cbz).use { source ->
            assertEquals(listOf("ComicInfo.xml", "Vol 1/1.png", "Vol 1/2.JPG", "Vol 1/10.jpg"), source.entryNames)
            assertEquals(listOf("Vol 1/1.png", "Vol 1/2.JPG", "Vol 1/10.jpg"), source.pages.map { it.name })
            assertEquals("T", source.comicInfo?.title)
            assertTrue(source.comicInfo!!.rightToLeft)
            kotlinx.coroutines.runBlocking {
                assertArrayEquals(bytes("10"), source.read(source.pages[2]) { it.readBytes() })
            }
        }
    }

    @Test
    fun storesUncompressedWithUtf8NamesAndNoExtraFields() {
        val cbz = repack(listOf("第1话/001.jpg" to bytes("a"), "第1话/002.jpg" to bytes("b")))
        val file = tmp.newFile().apply { writeBytes(cbz) }
        ZipFile.builder().setFile(file).get().use { zip ->
            val entries = zip.entries.toList()
            assertEquals(listOf("第1话/001.jpg", "第1话/002.jpg"), entries.map { it.name })
            entries.forEach {
                assertEquals(ZipArchiveEntry.STORED, it.method)
                assertTrue(it.generalPurposeBit.usesUTF8ForNames())
                assertEquals(0, it.extraFields.size)
            }
        }
    }

    @Test
    fun sameComicGivesSameBytesInAnyTimeZone() {
        val entries = listOf("b.jpg" to bytes("b"), "a.jpg" to bytes("a"), "ComicInfo.xml" to comicInfo)
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            val first = repack(entries)
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            val second = repack(entries)
            assertArrayEquals(first, second)
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun duplicateNamesKeepTheLastEntry() {
        val cbz = repack(listOf("1.jpg" to bytes("old"), "2.jpg" to bytes("2"), "1.jpg" to bytes("new")))
        open(cbz).use { source ->
            assertEquals(listOf("1.jpg", "2.jpg"), source.pages.map { it.name })
            kotlinx.coroutines.runBlocking {
                assertArrayEquals(bytes("new"), source.read(source.pages[0]) { it.readBytes() })
            }
        }
    }

    @Test
    fun skipsWhatIsNotNeededWithoutReadingIt() {
        val archive = FakeArchive(listOf("notes.txt" to "x".toByteArray(), "1.jpg" to bytes("1"), "../2.jpg" to bytes("2")))
        val workDir = File(tmp.root, "work")
        ComicArchiveRepacker.extract(archive, workDir).use {
            assertEquals(listOf("1.jpg"), it.pages)
            assertNull(it.comicInfo)
        }
        assertEquals(listOf("1.jpg"), archive.read)
    }

    @Test
    fun failsWithoutPagesAndCleansUp() {
        val workDir = File(tmp.root, "work")
        assertThrows(IOException::class.java) {
            ComicArchiveRepacker.extract(FakeArchive(listOf("a.txt" to "x".toByteArray())), workDir)
        }
        assertFalse(workDir.exists())
    }

    @Test
    fun encryptedEntryFails() {
        val workDir = File(tmp.root, "work")
        assertThrows(EncryptedArchiveException::class.java) {
            ComicArchiveRepacker.extract(FakeArchive(listOf("1.jpg" to bytes("1")), encrypted = setOf("1.jpg")), workDir)
        }
        assertFalse(workDir.exists())
    }

    @Test
    fun stopsAtTheSizeLimit() {
        val workDir = File(tmp.root, "work")
        val archive = FakeArchive(listOf("1.jpg" to ByteArray(600), "2.jpg" to ByteArray(600)))
        assertThrows(IOException::class.java) { ComicArchiveRepacker.extract(archive, workDir, maxBytes = 1000) }
        assertFalse(workDir.exists())
    }

    @Test
    fun recognisesExtensions() {
        listOf("a.cbr", "b.CB7", "c.cbt").forEach { assertTrue(it, ComicArchiveRepacker.isRepackable(it)) }
        listOf("a.cbz", "b.rar", "c.7z", "cbr", "d.cbr.txt").forEach { assertFalse(it, ComicArchiveRepacker.isRepackable(it)) }
    }

    @Test
    fun normalizesNames() {
        assertEquals("a/b.jpg", ComicArchiveRepacker.normalizeName("/a//./b.jpg"))
        assertEquals("a/b.jpg", ComicArchiveRepacker.normalizeName("a\\b.jpg"))
        assertNull(ComicArchiveRepacker.normalizeName("a/../b.jpg"))
        assertNull(ComicArchiveRepacker.normalizeName("/"))
    }
}
