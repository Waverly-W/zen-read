package com.zenread.data.library.txt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtChaptersTest {
    @Test
    fun `chinese and english headings`() {
        val chapters = listOf(
            "第一章 少年出山", "第123章", "第 3 章 风起", "第十二回 大闹天宫", "第二十章：终极之战", "第3章-遗失的记忆",
            "第一章你好", "第一百零八话", "正文 第一章 开始", "第１２章 全角数字",
            "序章", "序", "序 一个开始", "楔子", "引子", "前言", "后记", "尾声", "终章", "番外一 春节", "番外篇",
            "Chapter 1", "CHAPTER IV", "Chapter 12: The Journey", "chapter one", "Chapter Twenty-One",
            "Chap. 3 Another life", "Prologue", "EPILOGUE", "Preface",
        )
        for (line in chapters) assertEquals(line, HeadingKind.CHAPTER, HeadingMatcher.match(line))

        val volumes = listOf("第三卷", "第一卷 风云再起", "卷一", "卷二 归来", "第一部", "Volume 2", "Book I: Dawn", "Part 3")
        for (line in volumes) assertEquals(line, HeadingKind.VOLUME, HeadingMatcher.match(line))
    }

    @Test
    fun `false positives`() {
        val lines = listOf(
            "第一节课结束后，他走出教室。",
            "第一章就写得很好，",
            "第一次见面",
            "第三者插足",
            "卷起袖子",
            "序列号",
            "前言不搭后语",
            "他翻到第一章 继续读下去",
            "Chapter and verse",
            "Chapters 1 to 3",
            "Part 2 of the plan was simple.",
            "Prologues are boring",
            "第一章 " + "很".repeat(40),
            "",
        )
        for (line in lines) assertNull(line, HeadingMatcher.match(line))
    }

    private fun candidates(vararg items: Triple<HeadingKind, String, Long>) =
        items.mapIndexed { i, (kind, title, body) -> HeadingCandidate(i * 10, kind, title).apply { bodyChars = body } }

    private fun ch(title: String, body: Long) = Triple(HeadingKind.CHAPTER, title, body)
    private fun vol(title: String, body: Long) = Triple(HeadingKind.VOLUME, title, body)

    @Test
    fun `a copied table of contents stays text`() {
        val list = candidates(
            ch("第一章 开始", 0), ch("第二章 中间", 0), ch("第三章 结局", 0),
            ch("第一章\u3000开始", 3000), ch("第二章 中间", 3000), ch("第三章 结局", 3000),
        )
        val plan = ChapterPlanner.plan(list, 9_100)
        assertEquals(listOf(30, 40, 50), plan.map { it.line })
        assertEquals("第一章 开始", plan.first().title)
    }

    @Test
    fun `a volume followed directly by its first chapter is kept`() {
        val list = candidates(
            ch("序章", 500), vol("第一卷", 0), ch("第一章", 2000), ch("第二章", 2000), vol("第二卷", 0), ch("第三章", 2000),
        )
        val plan = ChapterPlanner.plan(list, 6_500)
        assertEquals(listOf(1, 1, 2, 2, 1, 2), plan.map { it.level })
    }

    @Test
    fun `two empty chapters in a row are not a table of contents`() {
        val list = candidates(ch("第一章", 0), ch("第二章", 0), ch("第三章", 3000))
        assertEquals(3, ChapterPlanner.plan(list, 3_000).size)
    }

    @Test
    fun `absurdly many tiny chapters mean no headings`() {
        val list = (0 until 200).map { HeadingCandidate(it * 2, HeadingKind.CHAPTER, "第${it}章").apply { bodyChars = 20 } }
        assertTrue(ChapterPlanner.plan(list, 200L * 24).isEmpty())
    }
}
