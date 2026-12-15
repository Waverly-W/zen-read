package com.zenread.data.library.folder

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderPlacerTest {
    /** Shelf folders as (name, parent) → id, like book_groups with BookGroupRepository.findOrCreate. */
    private class Shelf(existing: Map<Pair<String, String?>, String> = emptyMap()) {
        val folders = existing.toMutableMap()
        val created = mutableListOf<Pair<String, String?>>()
        var deleted = mutableSetOf<String>()

        fun exists(id: String) = id !in deleted && (id in folders.values || id == "here")

        fun findOrCreate(name: String, parent: String?): String =
            folders.getOrPut(name to parent) {
                created += name to parent
                "id${folders.size}"
            }
    }

    private fun placer(shelf: Shelf, placement: FolderPlacement, parent: String? = null, root: String = "中国文学") =
        FolderPlacer(placement, root, parent, { shelf.exists(it) }, { name, p -> shelf.findOrCreate(name, p) })

    @Test
    fun `mirror makes the picked folder and each subfolder, lazily`() = runBlocking {
        val shelf = Shelf()
        val placer = placer(shelf, FolderPlacement.MIRROR)
        assertEquals(emptyList<Pair<String, String?>>(), shelf.created)
        val root = placer.groupFor("")
        val nested = placer.groupFor("小说/古典")
        assertEquals(listOf("中国文学" to null, "小说" to root, "古典" to shelf.folders["小说" to root]), shelf.created)
        assertEquals(shelf.folders["古典" to shelf.folders["小说" to root]], nested)
    }

    @Test
    fun `an existing folder of the same name is reused`() = runBlocking {
        val shelf = Shelf(mapOf(("中国文学" to null) to "old"))
        val placer = placer(shelf, FolderPlacement.MIRROR)
        assertEquals("old", placer.groupFor(""))
        assertEquals(emptyList<Pair<String, String?>>(), shelf.created)
    }

    @Test
    fun `single folder puts every book in one folder`() = runBlocking {
        val shelf = Shelf()
        val placer = placer(shelf, FolderPlacement.SINGLE_FOLDER, parent = "here")
        val a = placer.groupFor("")
        val b = placer.groupFor("小说/古典")
        assertEquals(a, b)
        assertEquals(listOf<Pair<String, String?>>("中国文学" to "here"), shelf.created)
    }

    @Test
    fun `here makes no folder`() = runBlocking {
        val shelf = Shelf()
        assertEquals("here", placer(shelf, FolderPlacement.HERE, parent = "here").groupFor("小说"))
        assertNull(placer(shelf, FolderPlacement.HERE).groupFor("小说"))
        assertEquals(emptyList<Pair<String, String?>>(), shelf.created)
    }

    @Test
    fun `a deleted starting folder sends books to the top level`() = runBlocking {
        val shelf = Shelf()
        shelf.deleted += "here"
        assertNull(placer(shelf, FolderPlacement.HERE, parent = "here").groupFor(""))
        placer(shelf, FolderPlacement.MIRROR, parent = "here").groupFor("")
        assertEquals(listOf<Pair<String, String?>>("中国文学" to null), shelf.created)
    }

    @Test
    fun `long names are cut to 30 characters and blank ones add no level`() = runBlocking {
        val shelf = Shelf()
        val long = "很".repeat(40)
        val placer = placer(shelf, FolderPlacement.MIRROR, root = "  ")
        placer.groupFor(long)
        assertEquals(listOf<Pair<String, String?>>("很".repeat(30) to null), shelf.created)
    }
}
