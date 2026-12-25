package com.zenread.feature.reader

import com.zenread.core.model.TocItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TocTreeTest {
    private fun item(label: String, href: String, start: Float, level: Int = 1, children: List<TocItem> = emptyList()) =
        TocItem(label = label, href = href, level = level, startPercentage = start, children = children)

    // 卷一 (2 chapters), 卷二 (2 chapters, the second with a sub-entry), 后记
    private val toc = listOf(
        item(
            "卷一", "v1.xhtml", 0.0f,
            children = listOf(
                item("第一章", "c1.xhtml", 0.01f, 2),
                item("第二章", "c2.xhtml", 0.2f, 2),
            ),
        ),
        item(
            "卷二", "v2.xhtml", 0.4f,
            children = listOf(
                item("第三章", "c3.xhtml", 0.41f, 2),
                item(
                    "第四章", "c4.xhtml", 0.6f, 2,
                    children = listOf(item("第四章 下", "c4.xhtml#part2", 0.7f, 3)),
                ),
            ),
        ),
        item("后记", "after.xhtml", 0.9f),
    )

    @Test
    fun `collapsed entries hide their children`() {
        val rows = TocTree.visibleRows(toc, expanded = emptySet())
        assertEquals(listOf("卷一", "卷二", "后记"), rows.map { it.item.label })
        assertEquals(listOf(true, true, false), rows.map { it.expandable })
        assertEquals(listOf(false, false, false), rows.map { it.expanded })
    }

    @Test
    fun `expanded entries show their children one level deeper`() {
        val rows = TocTree.visibleRows(toc, expanded = setOf("1", "1.1"))
        assertEquals(listOf("卷一", "卷二", "第三章", "第四章", "第四章 下", "后记"), rows.map { it.item.label })
        assertEquals(listOf("0", "1", "1.0", "1.1", "1.1.0", "2"), rows.map { it.key })
        assertEquals(listOf(0, 0, 1, 1, 2, 0), rows.map { it.depth })
    }

    @Test
    fun `a child whose parent is collapsed stays hidden even if it is expanded`() {
        val rows = TocTree.visibleRows(toc, expanded = setOf("1.1"))
        assertEquals(listOf("卷一", "卷二", "后记"), rows.map { it.item.label })
    }

    @Test
    fun `expandable keys are every entry with children`() {
        assertEquals(setOf("0", "1", "1.1"), TocTree.expandableKeys(toc))
        assertEquals(8, TocTree.count(toc))
    }

    @Test
    fun `current entry matches the exact href first`() {
        assertEquals("1.1.0", TocTree.currentKey(toc, "c4.xhtml#part2", 0.75f))
        assertEquals("1.1", TocTree.currentKey(toc, "c4.xhtml", 0.65f))
    }

    @Test
    fun `current entry falls back to the same file`() {
        assertEquals("0.1", TocTree.currentKey(toc, "c2.xhtml#p30", 0.25f))
    }

    @Test
    fun `current entry falls back to the position when the href is unknown`() {
        assertEquals("1.0", TocTree.currentKey(toc, "illustration.xhtml", 0.5f))
        assertEquals("0.1", TocTree.currentKey(toc, null, 0.3f))
    }

    @Test
    fun `no current entry before the first one`() {
        val late = listOf(item("第一章", "c1.xhtml", 0.05f))
        assertNull(TocTree.currentKey(late, "cover.xhtml", 0.0f))
        assertNull(TocTree.currentKey(late, "cover.xhtml", null))
    }

    @Test
    fun `ancestors run outermost first`() {
        assertEquals(listOf("1", "1.1"), TocTree.ancestors("1.1.0"))
        assertEquals(emptyList<String>(), TocTree.ancestors("2"))
    }

    @Test
    fun `a short contents starts fully expanded`() {
        assertEquals(setOf("0", "1", "1.1"), TocTree.initialExpanded(toc, currentKey = "0.1"))
    }

    @Test
    fun `a long contents starts with only the current chapter's volume open`() {
        val chapters = (0 until 40).map { item("第${it}章", "c$it.xhtml", it / 80f, 2) }
        val long = listOf(
            item("卷一", "v1.xhtml", 0f, children = chapters),
            item("卷二", "v2.xhtml", 0.5f, children = chapters),
        )
        assertEquals(setOf("1"), TocTree.initialExpanded(long, currentKey = "1.12"))
        assertEquals(emptySet<String>(), TocTree.initialExpanded(long, currentKey = null))
    }

    @Test
    fun `a dragged position names the innermost chapter it falls in`() {
        val starts = TocTree.chapterStarts(toc)
        assertEquals("卷一", TocTree.chapterAt(starts, 0f))
        assertEquals("第二章", TocTree.chapterAt(starts, 0.39f))
        assertEquals("第四章 下", TocTree.chapterAt(starts, 0.7f))
        assertEquals("后记", TocTree.chapterAt(starts, 1f))
        // Before the first entry (a cover the contents leave out).
        assertNull(TocTree.chapterAt(TocTree.chapterStarts(toc.drop(1)), 0.1f))
    }

    @Test
    fun `contents without positions name no chapter`() {
        val unknown = listOf(item("第一章", "c1.xhtml", 0f), item("第二章", "c2.xhtml", 0f))
        assertNull(TocTree.chapterAt(TocTree.chapterStarts(unknown), 0.5f))
        assertNull(TocTree.chapterAt(TocTree.chapterStarts(emptyList()), 0.5f))
    }
}
