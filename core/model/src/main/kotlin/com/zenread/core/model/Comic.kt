package com.zenread.core.model

/** How a comic is read (docs/comic-reader.md §6). */
enum class ComicReadingMode { PAGED_LTR, PAGED_RTL, PAGED_VERTICAL, WEBTOON }

/** How a page fits the screen in the paged modes. MVP: the first three. */
enum class ComicScaleType { FIT_SCREEN, FIT_WIDTH, ORIGINAL, FIT_HEIGHT, SMART_FIT, STRETCH }

/** Where a zoomed page starts when it is larger than the screen. */
enum class ComicZoomStart { AUTOMATIC, LEFT, RIGHT, CENTER }

/** Tap zone layouts (§8.1). */
enum class ComicTapScheme { THIRDS, L_SHAPE, KINDLE, EDGE, DISABLED }

enum class ComicTapInvert { NONE, HORIZONTAL, VERTICAL, BOTH }

enum class ComicTapAction { PREV, NEXT, MENU }

enum class ComicDoublePage { AUTO, ON, OFF }

/** Wide (spread) pages on a single-page portrait screen. */
enum class ComicWidePage { NONE, SPLIT, ROTATE }

enum class ComicBackground { AUTO, BLACK, WHITE, GRAY }

enum class ComicWebtoonGap { NONE, SMALL }

/** Global comic defaults (DataStore `comic_settings`, §7). */
data class ComicSettings(
    val readingMode: ComicReadingMode = ComicReadingMode.PAGED_LTR,
    val autoDetectMode: Boolean = true,
    val scaleType: ComicScaleType = ComicScaleType.FIT_SCREEN,
    val zoomStart: ComicZoomStart = ComicZoomStart.AUTOMATIC,
    /** Two pages side by side in the paged left-to-right and right-to-left modes (§6). */
    val doublePage: ComicDoublePage = ComicDoublePage.AUTO,
    val cropBorders: Boolean = false,
    val widePage: ComicWidePage = ComicWidePage.NONE,
    val webtoonGap: ComicWebtoonGap = ComicWebtoonGap.NONE,
    val tapScheme: ComicTapScheme = ComicTapScheme.THIRDS,
    val tapInvert: ComicTapInvert = ComicTapInvert.NONE,
    val background: ComicBackground = ComicBackground.AUTO,
    val tapHintSeen: Boolean = false,
    /** Escape hatch for the first release: open CBZ in the WebView reader (§2). */
    val useLegacyReader: Boolean = false,
)

/** Per-book overrides (Room `comic_book_settings`, §7). Null = follow [ComicSettings]. */
data class ComicBookSettings(
    val readingMode: ComicReadingMode? = null,
    val scaleType: ComicScaleType? = null,
    val doublePage: ComicDoublePage? = null,
    val spreadOffset: Int = 0,
    val cropBorders: Boolean? = null,
    val widePage: ComicWidePage? = null,
    /**
     * PDF only: open the book in the comic reader, its pages rendered as images, instead of the
     * PDF reader. Kept by 「恢复默认」, which resets only the reading settings.
     */
    val pdfAsComic: Boolean = false,
)
