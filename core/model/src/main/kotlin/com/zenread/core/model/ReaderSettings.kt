package com.zenread.core.model

enum class PageTurnStyle(val jsName: String) {
    SLIDE("slide"),
    SCROLL("scroll"),
    NONE("noAnimation"),

    /**
     * Page curl: the page lifts at the corner and folds over like paper. foliate-js turns pages
     * without animation (`curl` counts as paginated there); the host draws the curl over the page.
     */
    CURL("curl"),
}

/**
 * How fast a page turn plays, in every animated [PageTurnStyle] and in the comic reader.
 * [durationScale] multiplies the animation's standard duration.
 */
enum class PageTurnSpeed(val durationScale: Float) {
    SLOW(1.8f),
    STANDARD(1f),
    FAST(0.6f),
    FASTEST(0.3f),
}

/** Page colors as CSS hex. [AUTO] follows the app's dark mode (Settings › Appearance). */
enum class ReadingTheme(val background: String, val text: String) {
    AUTO("", ""),
    PAPER("#FBFBF3", "#2B2B2B"),
    SEPIA("#F4ECD8", "#5B4636"),
    GREEN("#CCE8CF", "#2B3A2E"),
    NIGHT("#121212", "#C8C8C8"),

    /** Pure black with dimmed text, for OLED screens; what [AUTO] becomes in [DarkStyle.AMOLED]. */
    BLACK("#000000", "#A0A0A0"),
    ;

    val isDark: Boolean get() = this == NIGHT || this == BLACK

    /** @param amoled the app is in [DarkStyle.AMOLED]; only matters when [dark]. */
    fun resolve(dark: Boolean, amoled: Boolean = false): ReadingTheme = when (this) {
        AUTO -> when {
            !dark -> PAPER
            amoled -> BLACK
            else -> NIGHT
        }
        else -> this
    }
}

/**
 * Simplified ↔ Traditional Chinese conversion of the displayed text, done in the page
 * character by character (OpenCC tables), never changing text length. [jsName] is the
 * value `chinese-convert.js` expects.
 */
enum class ChineseConversion(val jsName: String) {
    OFF("off"),
    SIMPLIFIED_TO_TRADITIONAL("s2t"),
    TRADITIONAL_TO_SIMPLIFIED("t2s"),
}

/**
 * Pages side by side in paginated mode (text columns; PDF and fixed-layout spreads); scrolling is
 * always one column.
 */
enum class ColumnLayout {
    /** Two pages when the page is wide enough (text: over 720 CSS px; PDF and fixed layout: landscape only), else one. */
    AUTO,

    /** Always one page. */
    SINGLE,

    /** Two pages whenever the page is wide enough for them (tablets in portrait too), else one. */
    DOUBLE,
}

data class ReaderSettings(
    /** Font size in em, relative to the book's base size. */
    val fontScale: Float = 1.2f,
    val lineHeight: Float = 1.8f,
    /** Space between paragraphs in em (split above and below each paragraph). */
    val paragraphSpacing: Float = 1.0f,
    /** First-line indent in em (≈ CJK characters); [TEXT_INDENT_BOOK] keeps the book's own. */
    val textIndent: Float = TEXT_INDENT_BOOK,
    /** Horizontal page gap in percent of page width. */
    val sideMargin: Float = 6f,
    val pageTurn: PageTurnStyle = PageTurnStyle.SLIDE,
    val pageTurnSpeed: PageTurnSpeed = PageTurnSpeed.STANDARD,
    val theme: ReadingTheme = ReadingTheme.AUTO,
    /** Body font. */
    val font: ReaderFont = ReaderFont.Book,
    /** Separate face for Latin letters and digits; null uses [font] for everything. */
    val latinFont: ReaderFont? = null,
    /** CSS weight for body text, [FONT_WEIGHT_MIN]..[FONT_WEIGHT_MAX] in steps of 100. */
    val fontWeight: Int = 400,
    /**
     * Minutes the screen stays on after the last interaction while reading, one of
     * [SCREEN_ON_OPTIONS]; [SCREEN_ON_SYSTEM] leaves it to the system's screen timeout and
     * [SCREEN_ON_ALWAYS] keeps it on for as long as the book is open.
     */
    val screenOnMinutes: Int = 10,
    /** Volume down turns to the next page, volume up to the previous one. */
    val volumeKeyPaging: Boolean = false,
    val chineseConversion: ChineseConversion = ChineseConversion.OFF,
    val columnLayout: ColumnLayout = ColumnLayout.AUTO,
    /** Reading aids (docs/reading-aids.md); all off by default. */
    val progressInfo: ProgressInfo = ProgressInfo.OFF,
    val clock: ReaderClock = ReaderClock.OFF,
    /** Dims every paragraph but the current one (scrolling, or while listening). */
    val focusMode: Boolean = false,
) {
    companion object {
        const val SCREEN_ON_SYSTEM = 0
        const val SCREEN_ON_ALWAYS = -1
        val SCREEN_ON_OPTIONS = listOf(SCREEN_ON_SYSTEM, 5, 10, 30, SCREEN_ON_ALWAYS)
        const val FONT_SCALE_MIN = 0.8f
        const val FONT_SCALE_MAX = 2.4f
        const val LINE_HEIGHT_MIN = 1.2f
        const val LINE_HEIGHT_MAX = 2.6f
        const val PARAGRAPH_SPACING_MIN = 0f
        const val PARAGRAPH_SPACING_MAX = 3f
        /** foliate-js leaves the publisher's indent alone for negative values. */
        const val TEXT_INDENT_BOOK = -1f
        val TEXT_INDENT_OPTIONS = listOf(TEXT_INDENT_BOOK, 0f, 1f, 2f, 3f)
        const val SIDE_MARGIN_MIN = 2f
        const val SIDE_MARGIN_MAX = 16f
        const val FONT_WEIGHT_MIN = 300
        const val FONT_WEIGHT_MAX = 700
    }
}
