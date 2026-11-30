package com.zenread.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class EffectiveComicSettingsTest {
    private val global = ComicSettings(
        readingMode = ComicReadingMode.PAGED_VERTICAL,
        scaleType = ComicScaleType.FIT_WIDTH,
        doublePage = ComicDoublePage.AUTO,
        cropBorders = true,
        widePage = ComicWidePage.SPLIT,
        webtoonGap = ComicWebtoonGap.SMALL,
        tapScheme = ComicTapScheme.KINDLE,
        tapInvert = ComicTapInvert.BOTH,
        background = ComicBackground.GRAY,
        zoomStart = ComicZoomStart.RIGHT,
    )

    @Test
    fun `without overrides or detection everything follows the global defaults`() {
        val resolved = effective(global, ComicBookSettings(), detected = null)
        assertEquals(
            EffectiveComicSettings(
                readingMode = ComicReadingMode.PAGED_VERTICAL,
                scaleType = ComicScaleType.FIT_WIDTH,
                zoomStart = ComicZoomStart.RIGHT,
                doublePage = ComicDoublePage.AUTO,
                spreadOffset = 0,
                cropBorders = true,
                widePage = ComicWidePage.SPLIT,
                webtoonGap = ComicWebtoonGap.SMALL,
                tapScheme = ComicTapScheme.KINDLE,
                tapInvert = ComicTapInvert.BOTH,
                background = ComicBackground.GRAY,
            ),
            resolved,
        )
    }

    @Test
    fun `detected mode beats the global default when auto-detection is on`() {
        assertEquals(ComicReadingMode.WEBTOON, effective(global, ComicBookSettings(), ComicReadingMode.WEBTOON).readingMode)
    }

    @Test
    fun `detected mode is ignored when auto-detection is off`() {
        val off = global.copy(autoDetectMode = false)
        assertEquals(ComicReadingMode.PAGED_VERTICAL, effective(off, ComicBookSettings(), ComicReadingMode.WEBTOON).readingMode)
    }

    @Test
    fun `book override beats detection and global`() {
        val book = ComicBookSettings(readingMode = ComicReadingMode.PAGED_LTR)
        assertEquals(ComicReadingMode.PAGED_LTR, effective(global, book, ComicReadingMode.PAGED_RTL).readingMode)
        assertEquals(
            ComicReadingMode.PAGED_LTR,
            effective(global.copy(autoDetectMode = false), book, ComicReadingMode.PAGED_RTL).readingMode,
        )
    }

    @Test
    fun `every book override applies and detection only touches the reading mode`() {
        val book = ComicBookSettings(
            scaleType = ComicScaleType.ORIGINAL,
            doublePage = ComicDoublePage.OFF,
            spreadOffset = 1,
            cropBorders = false,
            widePage = ComicWidePage.ROTATE,
        )
        val resolved = effective(global, book, ComicReadingMode.PAGED_RTL)
        assertEquals(ComicReadingMode.PAGED_RTL, resolved.readingMode)
        assertEquals(ComicScaleType.ORIGINAL, resolved.scaleType)
        assertEquals(ComicDoublePage.OFF, resolved.doublePage)
        assertEquals(1, resolved.spreadOffset)
        assertEquals(false, resolved.cropBorders)
        assertEquals(ComicWidePage.ROTATE, resolved.widePage)
        // Global-only settings are untouched.
        assertEquals(ComicWebtoonGap.SMALL, resolved.webtoonGap)
        assertEquals(ComicTapScheme.KINDLE, resolved.tapScheme)
        assertEquals(ComicBackground.GRAY, resolved.background)
    }
}
