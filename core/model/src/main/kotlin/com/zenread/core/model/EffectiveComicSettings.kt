package com.zenread.core.model

/**
 * The comic settings a reader actually uses for one book: [ComicSettings] with the book's
 * [ComicBookSettings] overrides and the auto-detected reading mode applied (see [effective]).
 */
data class EffectiveComicSettings(
    val readingMode: ComicReadingMode,
    val scaleType: ComicScaleType,
    val zoomStart: ComicZoomStart,
    val doublePage: ComicDoublePage,
    /** Shifts double-page pairing by this many pages (§6 「错位」); per book only. */
    val spreadOffset: Int,
    val cropBorders: Boolean,
    val widePage: ComicWidePage,
    val webtoonGap: ComicWebtoonGap,
    val tapScheme: ComicTapScheme,
    val tapInvert: ComicTapInvert,
    val background: ComicBackground,
)

/**
 * Resolves the settings for one book (docs/comic-reader.md §6–§7). Each value comes from the
 * book's override when it has one, otherwise from [global]. The reading mode alone may also
 * come from [detected] (ComicInfo `Manga`, page shapes): it is used only when the book has no
 * mode of its own and [ComicSettings.autoDetectMode] is on. Detected modes are never stored.
 */
fun effective(
    global: ComicSettings,
    book: ComicBookSettings,
    detected: ComicReadingMode?,
): EffectiveComicSettings = EffectiveComicSettings(
    readingMode = book.readingMode
        ?: detected?.takeIf { global.autoDetectMode }
        ?: global.readingMode,
    scaleType = book.scaleType ?: global.scaleType,
    zoomStart = global.zoomStart,
    doublePage = book.doublePage ?: global.doublePage,
    spreadOffset = book.spreadOffset,
    cropBorders = book.cropBorders ?: global.cropBorders,
    widePage = book.widePage ?: global.widePage,
    webtoonGap = global.webtoonGap,
    tapScheme = global.tapScheme,
    tapInvert = global.tapInvert,
    background = global.background,
)
