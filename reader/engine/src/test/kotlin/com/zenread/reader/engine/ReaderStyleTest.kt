package com.zenread.reader.engine

import com.zenread.core.model.ChineseConversion
import com.zenread.core.model.ColumnLayout
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.core.model.TextRule
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStyleTest {
    private fun style(settings: ReaderSettings) = ReaderStyle.build(settings, ReadingTheme.PAPER, "zh-CN")

    @Test
    fun `line height, paragraph spacing and indent are passed separately`() {
        val s = style(ReaderSettings(lineHeight = 2.0f, paragraphSpacing = 1.5f, textIndent = 2f))
        assertEquals(2.0f, s["spacing"]!!.jsonPrimitive.float)
        assertEquals(1.5f, s["paragraphSpacing"]!!.jsonPrimitive.float)
        assertEquals(2f, s["textIndent"]!!.jsonPrimitive.float)
    }

    @Test
    fun `articles add the newspaper style and are not justified`() {
        val book = style(ReaderSettings())
        assertEquals(false, book["customCSSEnabled"]!!.jsonPrimitive.boolean)
        assertEquals(true, book["justify"]!!.jsonPrimitive.boolean)
        val article = ReaderStyle.build(ReaderSettings(), ReadingTheme.PAPER, "zh-CN", article = true)
        assertEquals(true, article["customCSSEnabled"]!!.jsonPrimitive.boolean)
        assertEquals(false, article["justify"]!!.jsonPrimitive.boolean)
        assertTrue(article["customCSS"]!!.jsonPrimitive.content.contains("header.article-header h1"))
    }

    @Test
    fun `text rules are passed in the shape the page reads`() {
        assertEquals(0, style(ReaderSettings())["customTextFilters"]!!.jsonArray.size)
        val rules = listOf(
            TextRule(id = "a", pattern = "x+", replacement = "y", regex = true),
            TextRule(id = "b", pattern = "ad", hideParagraph = true),
        )
        val filters = ReaderStyle.build(ReaderSettings(), ReadingTheme.PAPER, "zh-CN", textRules = rules)["customTextFilters"]
        assertEquals(
            """[{"id":"a","pattern":"x+","replacement":"y","regex":true,"filterMode":"text"},""" +
                """{"id":"b","pattern":"ad","replacement":"","regex":false,"filterMode":"paragraph"}]""",
            filters.toString(),
        )
    }

    @Test
    fun `default indent keeps the book's own`() {
        val s = style(ReaderSettings())
        // foliate-js skips its text-indent rule for negative values.
        assertEquals(ReaderSettings.TEXT_INDENT_BOOK, s["textIndent"]!!.jsonPrimitive.float)
        assertEquals(1.0f, s["paragraphSpacing"]!!.jsonPrimitive.float)
    }

    @Test
    fun `column layout maps to foliate max column count`() {
        assertEquals(0, style(ReaderSettings())["maxColumnCount"]!!.jsonPrimitive.int)
        assertEquals(1, style(ReaderSettings(columnLayout = ColumnLayout.SINGLE))["maxColumnCount"]!!.jsonPrimitive.int)
        assertEquals(2, style(ReaderSettings(columnLayout = ColumnLayout.DOUBLE))["maxColumnCount"]!!.jsonPrimitive.int)
        assertEquals(720, style(ReaderSettings())["columnThreshold"]!!.jsonPrimitive.int)
    }

    @Test
    fun `page curl is its own page turn style`() {
        assertEquals("curl", style(ReaderSettings(pageTurn = PageTurnStyle.CURL))["pageTurnStyle"]!!.jsonPrimitive.content)
    }

    @Test
    fun `page turn speed scales the page's animations`() {
        assertEquals(1f, style(ReaderSettings())["pageTurnDurationScale"]!!.jsonPrimitive.float)
        PageTurnSpeed.entries.forEach { speed ->
            val scale = style(ReaderSettings(pageTurnSpeed = speed))["pageTurnDurationScale"]!!.jsonPrimitive.float
            assertEquals(speed.durationScale, scale)
            // reader-motion.js ignores scales outside this range.
            assertTrue(scale in 0.1f..4f)
        }
    }

    @Test
    fun `chinese conversion uses the page's mode names`() {
        assertEquals("off", style(ReaderSettings())["chineseConversion"]!!.jsonPrimitive.content)
        assertEquals(
            "s2t",
            style(ReaderSettings(chineseConversion = ChineseConversion.SIMPLIFIED_TO_TRADITIONAL))["chineseConversion"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "t2s",
            style(ReaderSettings(chineseConversion = ChineseConversion.TRADITIONAL_TO_SIMPLIFIED))["chineseConversion"]!!.jsonPrimitive.content,
        )
    }
}
