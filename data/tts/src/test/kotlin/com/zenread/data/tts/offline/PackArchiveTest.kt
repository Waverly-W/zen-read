package com.zenread.data.tts.offline

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PackArchiveTest {
    private fun archive(vararg files: Pair<String, String>, dirs: List<String> = emptyList()): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            dirs.forEach { tar.putArchiveEntry(TarArchiveEntry(it)); tar.closeArchiveEntry() }
            files.forEach { (name, text) ->
                val data = text.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun extractsOnlyTheRootAndHashesTheWholeArchive() {
        val data = archive(
            "pack/model.onnx" to "model",
            "pack/espeak-ng-data/voices/zh" to "voice",
            "other/readme.txt" to "outside",
            "pack/dict/jieba.dict" to "skipped",
            "pack/dictionary.txt" to "kept",
            "pack/../../escape.txt" to "evil",
            dirs = listOf("pack/", "pack/dict/", "pack/espeak-ng-data/"),
        )
        val target = Files.createTempDirectory("pack").toFile()
        var lastRead = 0L
        val digest = PackArchive.extract(ByteArrayInputStream(data), "pack", target, skipped = listOf("dict")) { lastRead = it }

        assertEquals(sha256(data), digest)
        assertEquals(data.size.toLong(), lastRead)
        assertEquals("model", target.resolve("model.onnx").readText())
        assertEquals("voice", target.resolve("espeak-ng-data/voices/zh").readText())
        assertFalse(target.resolve("dict").exists())
        assertEquals("kept", target.resolve("dictionary.txt").readText())
        assertFalse(target.resolve("readme.txt").exists())
        assertFalse(target.parentFile.resolve("escape.txt").exists())
        target.deleteRecursively()
    }

    @Test
    fun relativePathStripsTheRoot() {
        assertEquals("a/b.txt", PackArchive.relativePath("./root/a/b.txt", "root"))
        assertEquals("dict", PackArchive.relativePath("root/dict/", "root"))
        assertNull(PackArchive.relativePath("root/", "root"))
        assertNull(PackArchive.relativePath("rootx/a", "root"))
    }

    @Test(expected = java.io.IOException::class)
    fun importingAFileThatIsNotABzip2ArchiveFails() {
        val target = Files.createTempDirectory("pack").toFile()
        try {
            PackArchive.extract(ByteArrayInputStream("%PDF-1.7 not a voice pack".toByteArray()), "pack", target)
        } finally {
            target.deleteRecursively()
        }
    }

    @Test
    fun anotherPacksArchiveFailsAtItsFirstFile() {
        val data = archive("other-pack/model.onnx" to "model", "other-pack/tokens.txt" to "tokens")
        val target = Files.createTempDirectory("pack").toFile()
        try {
            PackArchive.extract(ByteArrayInputStream(data), "pack", target)
            fail("expected ForeignArchive")
        } catch (_: PackArchive.ForeignArchive) {
            assertTrue(target.listFiles().isNullOrEmpty())
        } finally {
            target.deleteRecursively()
        }
    }

    @Test
    fun aRootDirectoryEntryAndStrayFilesAfterTheRootAreFine() {
        val data = archive("pack/model.onnx" to "model", "other/readme.txt" to "outside", dirs = listOf("./", "pack/"))
        val target = Files.createTempDirectory("pack").toFile()
        try {
            assertEquals(sha256(data), PackArchive.extract(ByteArrayInputStream(data), "pack", target))
            assertEquals("model", target.resolve("model.onnx").readText())
        } finally {
            target.deleteRecursively()
        }
    }

    @Test
    fun aChecksumMismatchOnImportMeansTheWrongFile() {
        assertEquals(PackState.Reason.WRONG_FILE, OfflineModelStore.failureReason(PackState.Reason.CHECKSUM, imported = true))
        assertEquals(PackState.Reason.CHECKSUM, OfflineModelStore.failureReason(PackState.Reason.CHECKSUM, imported = false))
        assertEquals(PackState.Reason.NO_SPACE, OfflineModelStore.failureReason(PackState.Reason.NO_SPACE, imported = true))
    }
}
