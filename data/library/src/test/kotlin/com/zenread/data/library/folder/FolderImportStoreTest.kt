package com.zenread.data.library.folder

import com.zenread.data.library.ImportFailure
import com.zenread.data.library.folder.FolderImportManifest.Entry
import com.zenread.data.library.folder.FolderImportManifest.Status
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderImportStoreTest {
    private val dir = Files.createTempDirectory("folder-import").toFile()
    private val store = FolderImportStore(dir)

    private fun manifest(id: String, createdAt: Long) = FolderImportManifest(
        id = id,
        treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABooks",
        rootName = "Books",
        placement = FolderPlacement.MIRROR,
        parentGroupId = null,
        entries = listOf(Entry("d1", "a.epub", "", 10), Entry("d2", "b.pdf", "小说", 20)),
        createdAt = createdAt,
    )

    @Test
    fun `a manifest round-trips with its progress`() = runBlocking {
        store.write(manifest("one", 1))
        store.update("one") { m ->
            m.copy(entries = listOf(m.entries[0].copy(status = Status.IMPORTED, bookId = 7), m.entries[1].copy(status = Status.FAILED, failure = ImportFailure.ENCRYPTED)))
        }
        val read = store.read("one")!!
        assertEquals(2, read.done)
        assertEquals(1, read.count(Status.FAILED))
        assertEquals(ImportFailure.ENCRYPTED, read.entries[1].failure)
        assertEquals(7L, read.entries[0].bookId)
    }

    @Test
    fun `all lists manifests oldest first and delete removes one`() = runBlocking {
        store.write(manifest("late", 20))
        store.write(manifest("early", 10))
        assertEquals(listOf("early", "late"), store.all().map { it.id })
        store.delete("early")
        assertEquals(listOf("late"), store.all().map { it.id })
        assertNull(store.read("early"))
        assertNull(store.update("early") { it })
    }

    @Test
    fun `results recorded one by one are part of the manifest`() = runBlocking {
        val start = manifest("one", 1)
        store.write(start)
        store.record("one", 0, start.entries[0].copy(status = Status.IMPORTED, bookId = 7))
        assertEquals(listOf(Status.IMPORTED, Status.PENDING), store.read("one")!!.entries.map { it.status })
        store.record("one", 1, start.entries[1].copy(status = Status.FAILED, failure = ImportFailure.ENCRYPTED))

        // A new process, and then the whole write at the end of the import.
        val finished = FolderImportStore(dir).update("one") { it.copy(finished = true) }!!
        assertEquals(listOf(Status.IMPORTED, Status.FAILED), finished.entries.map { it.status })
        assertEquals(finished, store.read("one"))
        assertEquals(listOf("one.json"), dir.list()!!.toList())
    }

    @Test
    fun `a result cut short by the process dying costs only that book`() = runBlocking {
        val start = manifest("one", 1)
        store.write(start)
        dir.resolve("one.log").writeText("\n{\"index\":1,\"entry\":{\"docum")
        store.record("one", 0, start.entries[0].copy(status = Status.DUPLICATE, bookId = 3))
        assertEquals(listOf(Status.DUPLICATE, Status.PENDING), store.read("one")!!.entries.map { it.status })
    }

    @Test
    fun `an import does not inherit results of a deleted one`() = runBlocking {
        val start = manifest("one", 1)
        store.write(start)
        store.record("one", 0, start.entries[0].copy(status = Status.IMPORTED, bookId = 7))
        store.delete("one")
        store.write(start)
        assertEquals(0, store.read("one")!!.done)
    }

    @Test
    fun `a damaged file reads as missing`() = runBlocking {
        dir.resolve("bad.json").writeText("{not json")
        assertNull(store.read("bad"))
        assertEquals(emptyList<String>(), store.all().map { it.id })
    }
}
