package com.zenread.feature.library

import com.zenread.core.model.BookGroup
import java.text.Collator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderTreeTest {
    private val collator = Collator.getInstance(Locale.ENGLISH)

    private fun tree(vararg groups: BookGroup) = FolderTree(groups.toList(), collator)

    @Test
    fun `children are sorted by name and paths run from the top`() {
        val t = tree(
            BookGroup("f", "Fiction", 1),
            BookGroup("b", "biography", 2),
            BookGroup("s", "Sci-fi", 3, parentId = "f"),
            BookGroup("c", "Classics", 4, parentId = "f"),
            BookGroup("r", "Russian", 5, parentId = "c"),
        )
        assertEquals(listOf("b", "f"), t.childrenOf(null).map { it.id })
        assertEquals(listOf("c", "s"), t.childrenOf("f").map { it.id })
        assertEquals(listOf("f", "c", "r"), t.pathTo("r").map { it.id })
        assertEquals(setOf("f", "s", "c", "r"), t.subtree("f"))
        assertEquals(
            listOf("b" to 0, "f" to 0, "c" to 1, "r" to 2, "s" to 1),
            t.flatten().map { (g, depth) -> g.id to depth },
        )
    }

    @Test
    fun `a missing parent puts the folder at the top level`() {
        val t = tree(BookGroup("a", "A", 1, parentId = "gone"))
        assertNull(t.parentOf("a"))
        assertEquals(listOf("a"), t.childrenOf(null).map { it.id })
    }

    @Test
    fun `folders in a loop sit at the top level, their subfolders stay below them`() {
        val t = tree(
            BookGroup("a", "A", 1, parentId = "b"),
            BookGroup("b", "B", 2, parentId = "a"),
            BookGroup("c", "C", 3, parentId = "a"),
        )
        assertNull(t.parentOf("a"))
        assertNull(t.parentOf("b"))
        assertEquals("a", t.parentOf("c"))
        assertEquals(listOf("a", "b"), t.childrenOf(null).map { it.id })
        assertEquals(listOf("a", "c"), t.pathTo("c").map { it.id })
    }

    @Test
    fun `path labels run from the top, empty for the top level`() {
        val t = tree(
            BookGroup("f", "Fiction", 1),
            BookGroup("c", "Classics", 2, parentId = "f"),
        )
        assertEquals("Fiction / Classics", t.pathLabel("c"))
        assertEquals("Fiction", t.pathLabel("f"))
        assertEquals("Fiction > Classics", t.pathLabel("c", separator = " > "))
        assertEquals("", t.pathLabel(null))
        assertEquals("", t.pathLabel("gone"))
    }
}
