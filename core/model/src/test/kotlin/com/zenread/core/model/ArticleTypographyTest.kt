package com.zenread.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ArticleTypographyTest {
    @Test
    fun `articles take their own type, scroll, and share everything else with books`() {
        val book = ReaderSettings(
            fontScale = 1.4f,
            lineHeight = 2.0f,
            textIndent = 2f,
            pageTurn = PageTurnStyle.SLIDE,
            theme = ReadingTheme.SEPIA,
            columnLayout = ColumnLayout.AUTO,
            focusMode = true,
        )
        val article = ArticleTypography.DEFAULTS.copy(fontScale = 1.0f, font = ReaderFont.System(SystemFontFamily.SANS_SERIF))
        val applied = ArticleTypography.apply(book, article)
        assertEquals(1.0f, applied.fontScale)
        assertEquals(ArticleTypography.DEFAULTS.lineHeight, applied.lineHeight)
        assertEquals(ReaderFont.System(SystemFontFamily.SANS_SERIF), applied.font)
        assertEquals(0f, applied.textIndent)
        assertEquals(PageTurnStyle.SCROLL, applied.pageTurn)
        assertEquals(ColumnLayout.SINGLE, applied.columnLayout)
        assertEquals(ReadingTheme.SEPIA, applied.theme)
        assertEquals(true, applied.focusMode)
    }
}
