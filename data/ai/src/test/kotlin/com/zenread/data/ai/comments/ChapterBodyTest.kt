package com.zenread.data.ai.comments

import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterBodyTest {
    private fun ps(vararg texts: String) = texts.map { Paragraph(it, "cfi-$it") }
    private fun body(title: String, vararg texts: String) = CommentGenerator.bodyOf(ps(*texts), title).map { it.text }

    @Test
    fun dropsTheRepeatedTitle() {
        assertEquals(listOf("他耸了耸肩？"), body("第1章", "第1章", "他耸了耸肩？"))
        assertEquals(listOf("正文。"), body("第一章 风起", "第一章　风起", "正文。"))
    }

    @Test
    fun dropsHeadingShapedLinesAndSubtitles() {
        assertEquals(listOf("正文。"), body("风起", "第一卷", "第三章 风起", "正文。"))
        assertEquals(listOf("It was dark."), body("", "Chapter 3", "It was dark."))
        assertEquals(listOf("正文。"), body("楔子", "", "楔子", "正文。"))
    }

    @Test
    fun keepsProse() {
        assertEquals(listOf("第一章写得很好。", "正文。"), body("第一章", "第一章写得很好。", "正文。"))
        assertEquals(listOf("风起了", "正文。"), body("", "风起了", "正文。"))
        assertEquals(listOf("正文。", "第二章"), body("第一章", "正文。", "第二章"))
    }
}
