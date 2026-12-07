package com.zenread.core.model

/**
 * Web articles (docs/feeds.md) read in their own layout: always scrolled, newspaper-like type
 * (reader/engine `ArticleStyle`), and their own size, spacing, width and font, kept apart from
 * the book settings. Everything else (theme, screen timeout, reading aids…) is shared.
 */
object ArticleTypography {
    /** The article fields' defaults; only the fields [apply] takes are used. */
    val DEFAULTS = ReaderSettings(
        fontScale = 1.1f,
        lineHeight = 1.75f,
        paragraphSpacing = 1.1f,
        textIndent = 0f,
        sideMargin = 6f,
        font = ReaderFont.System(SystemFontFamily.SERIF),
        latinFont = null,
        fontWeight = 400,
    )

    /** [book] settings with the article's own typography, scrolled and without first-line indent. */
    fun apply(book: ReaderSettings, article: ReaderSettings): ReaderSettings = book.copy(
        fontScale = article.fontScale,
        lineHeight = article.lineHeight,
        paragraphSpacing = article.paragraphSpacing,
        sideMargin = article.sideMargin,
        font = article.font,
        latinFont = article.latinFont,
        fontWeight = article.fontWeight,
        textIndent = 0f,
        pageTurn = PageTurnStyle.SCROLL,
        columnLayout = ColumnLayout.SINGLE,
    )
}
