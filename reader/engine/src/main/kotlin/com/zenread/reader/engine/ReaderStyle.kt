package com.zenread.reader.engine

import com.zenread.core.model.ColumnLayout
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.core.model.TextRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Builds the `style` object foliate-js expects (see upstream `generateUrl`).
 * Keys this app does not expose yet are pinned to upstream defaults.
 *
 * @param topInset/bottomInset CSS px reserved for system bars and reader chrome.
 * @param article a web article: adds [ArticleStyle] and leaves paragraphs ragged-right.
 *   The caller passes settings already in the article layout (`ArticleTypography.apply`).
 * @param highlightRules in-text highlight rules (docs/highlight-rules.md); changing them repaints
 *   without laying the page out again.
 * @param textRules the rules at work in this book, in order (`TextRules.forBook`, docs/text-rules.md).
 */
object ReaderStyle {
    fun build(
        settings: ReaderSettings,
        theme: ReadingTheme,
        locale: String,
        topInset: Int = 0,
        bottomInset: Int = 0,
        article: Boolean = false,
        highlightRules: List<PageHighlightRule> = emptyList(),
        textRules: List<TextRule> = emptyList(),
    ): JsonObject = buildJsonObject {
        // Layout and typography the user controls.
        put("fontSize", settings.fontScale)
        put("spacing", settings.lineHeight)
        put("paragraphSpacing", settings.paragraphSpacing)
        put("textIndent", settings.textIndent)
        put("sideMargin", settings.sideMargin)
        put("pageTurnStyle", settings.pageTurn.jsName)
        put("pageTurnDurationScale", settings.pageTurnSpeed.durationScale)
        put("fontColor", theme.text)
        put("backgroundColor", theme.background)
        put("topMargin", 24 + topInset)
        put("bottomMargin", 24 + bottomInset)

        // Fonts: see ReaderFontStyle for the foliate-js name/path contract.
        val body = ReaderFontStyle.body(settings.font)
        val latin = ReaderFontStyle.latin(settings.latinFont)
        put("fontName", body.name)
        put("fontPath", body.path)
        put("englishFontName", latin?.name)
        put("englishFontPath", latin?.path)
        put("fontWeight", settings.fontWeight)

        // Display options (see chinese-convert.js and paginator.js #measureLayout).
        put("chineseConversion", settings.chineseConversion.jsName)
        put("maxColumnCount", maxColumnCount(settings.columnLayout))
        put("columnThreshold", COLUMN_THRESHOLD_PX)

        // Fixed for now.
        put("simulateBold", false)
        put("letterSpacing", 0)
        put("headingFontSize", 1.0)
        put("justify", !article)
        put("hyphenate", false)
        put("textAlign", "auto")
        put("writingMode", "auto")
        put("useBookStyles", false)

        // Platform behavior.
        put("mobileTouchPaging", true)
        put("mobileImageFit", true)
        put("desktopPageInput", false)
        put("desktopZoomModifier", "ctrl")
        put("keyboardShortcutTurnPage", false)
        put("readerShortcuts", JsonObject(emptyMap()))
        put("tapOnlyPageTurn", false)
        put("longPressSelectParagraph", false)
        put("selectionLocale", locale)
        put("selectionSafeInsets", JsonNull)
        put("scrollPagePercent", 80)
        put("scrollAutoAlign", true)
        put("continuousScroll", true)
        put("eInkMode", false)
        put("eInkDisableAnimations", true)
        put("readingNightMode", false)
        put("verticalPageInsets", JsonNull)
        put("verticalPageChrome", JsonNull)
        put("verticalRedFrame", false)
        put("backgroundImage", "none")
        put("bgimgBlur", 0)
        put("bgimgOpacity", 1)
        put("bgimgFit", "cover")
        put("allowScript", false)
        put("readerScriptEvents", false)
        put("customTextFilters", textFilters(textRules))
        put("customCSS", if (article) ArticleStyle.CSS else "")
        put("customHighlightRules", JsonArray(highlightRules.take(PageHighlightRule.MAX_RULES).map { it.toJson() }))
        // Zen Read's own key: upstream ties the rules to customCSSEnabled, which changes the layout.
        put("customHighlightEnabled", highlightRules.isNotEmpty())
        put("customCSSEnabled", article)
        put("codeHighlightTheme", "default")
    }

    /** Rules as `text-filter.js` reads them. `scope` and the other upstream fields are not used. */
    private fun textFilters(rules: List<TextRule>): JsonArray = buildJsonArray {
        for (rule in rules) addJsonObject {
            put("id", rule.id)
            put("pattern", rule.pattern)
            put("replacement", rule.replacement)
            put("regex", rule.regex)
            put("filterMode", if (rule.hideParagraph) "paragraph" else "text")
        }
    }

    /**
     * foliate-js `max-column-count`: 0 lets the paginator use two columns once the page is wider
     * than [COLUMN_THRESHOLD_PX] CSS px (landscape phones, tablets in either orientation), 1 forces
     * one, 2 asks for two once the page is at least `MIN_SPREAD_WIDTH` (page-spread.js) wide.
     * Fixed-layout books and PDFs read it for their spreads (fixed-layout.js), where 0 means
     * landscape only; scrolled flow ignores it.
     */
    fun maxColumnCount(layout: ColumnLayout): Int = when (layout) {
        ColumnLayout.AUTO -> 0
        ColumnLayout.SINGLE -> 1
        ColumnLayout.DOUBLE -> 2
    }

    /** Page width (CSS px) above which [ColumnLayout.AUTO] shows two columns; upstream default. */
    const val COLUMN_THRESHOLD_PX = 720
}
