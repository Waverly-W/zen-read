package com.zenread.reader.comic.render

import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicZoomStart
import com.zenread.reader.comic.PageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicZoomMathTest {
    private val phone = PageSize(1080, 2400)

    @Test fun fitScreenUsesTheSmallerRatio() {
        // 2000×3000: width ratio 0.54, height ratio 0.8 → 0.54
        assertEquals(ComicScale(0.54f), comicFitScale(ComicScaleType.FIT_SCREEN, PageSize(2000, 3000), phone))
        // Wide spread on a portrait phone fits the width as well.
        assertEquals(ComicScale(0.27f), comicFitScale(ComicScaleType.FIT_SCREEN, PageSize(4000, 3000), phone))
    }

    @Test fun fitWidthHeightOriginalStretch() {
        val page = PageSize(2000, 3000)
        assertEquals(ComicScale(0.54f), comicFitScale(ComicScaleType.FIT_WIDTH, page, phone))
        assertEquals(ComicScale(0.8f), comicFitScale(ComicScaleType.FIT_HEIGHT, page, phone))
        assertEquals(ComicScale(1f), comicFitScale(ComicScaleType.ORIGINAL, page, phone))
        assertEquals(ComicScale(0.54f, 0.8f), comicFitScale(ComicScaleType.STRETCH, page, phone))
    }

    @Test fun smartFitFitsHeightForSpreadsOnPortraitScreens() {
        assertEquals(ComicScale(0.8f), comicFitScale(ComicScaleType.SMART_FIT, PageSize(4000, 3000), phone))
        assertEquals(ComicScale(0.54f), comicFitScale(ComicScaleType.SMART_FIT, PageSize(2000, 3000), phone))
        val landscape = PageSize(2400, 1080)
        // On a landscape screen a spread just fits the screen: min(0.6, 0.36).
        assertEquals(ComicScale(0.36f), comicFitScale(ComicScaleType.SMART_FIT, PageSize(4000, 3000), landscape))
    }

    @Test fun degenerateSizesDoNotDivideByZero() {
        assertEquals(ComicScale(1f), comicFitScale(ComicScaleType.FIT_SCREEN, PageSize(0, 0), phone))
        assertEquals(ComicScale(1f), comicFitScale(ComicScaleType.FIT_WIDTH, PageSize(100, 100), PageSize(0, 0)))
    }

    @Test fun startBiasCentresAxesThatFit() {
        assertEquals(ComicBias(0f, 0f), comicStartBias(1080f, 1600f, phone, ComicZoomStart.AUTOMATIC, rightToLeft = true))
    }

    @Test fun automaticStartFollowsReadingDirection() {
        // FIT_HEIGHT spread: overflows horizontally only.
        assertEquals(ComicBias(1f, 0f), comicStartBias(3200f, 2400f, phone, ComicZoomStart.AUTOMATIC, rightToLeft = true))
        assertEquals(ComicBias(-1f, 0f), comicStartBias(3200f, 2400f, phone, ComicZoomStart.AUTOMATIC, rightToLeft = false))
        // ORIGINAL big page: top-right for RTL, top-left otherwise.
        assertEquals(ComicBias(1f, -1f), comicStartBias(2000f, 3000f, phone, ComicZoomStart.AUTOMATIC, rightToLeft = true))
        assertEquals(ComicBias(-1f, -1f), comicStartBias(2000f, 3000f, phone, ComicZoomStart.AUTOMATIC, rightToLeft = false))
    }

    @Test fun explicitStartsIgnoreDirection() {
        assertEquals(ComicBias(-1f, -1f), comicStartBias(2000f, 3000f, phone, ComicZoomStart.LEFT, rightToLeft = true))
        assertEquals(ComicBias(1f, -1f), comicStartBias(2000f, 3000f, phone, ComicZoomStart.RIGHT, rightToLeft = false))
        assertEquals(ComicBias(0f, -1f), comicStartBias(2000f, 3000f, phone, ComicZoomStart.CENTER, rightToLeft = true))
        // FIT_WIDTH tall page: only the vertical axis overflows → top, centred horizontally.
        assertEquals(ComicBias(0f, -1f), comicStartBias(1080f, 5000f, phone, ComicZoomStart.RIGHT, rightToLeft = false))
    }

    @Test fun subPixelOverflowIsRounding() {
        assertEquals(ComicBias(0f, 0f), comicStartBias(1080.4f, 2400.4f, phone, ComicZoomStart.LEFT, rightToLeft = false))
    }

    @Test fun largePages() {
        assertFalse(isLargeComicPage(PageSize(1600, 2400), phone))
        // More than four screens of pixels.
        assertTrue(isLargeComicPage(PageSize(4000, 3000), phone))
        // Any side above 4096, even with few pixels.
        assertTrue(isLargeComicPage(PageSize(800, 40000), phone))
        assertTrue(isLargeComicPage(PageSize(4097, 100), phone))
        assertFalse(isLargeComicPage(PageSize(4096, 100), phone))
    }

    @Test fun decodeSizeNeverExceedsThePageOrOneAndAHalfScreens() {
        // Smaller than the screen: decoded as is.
        assertEquals(PageSize(800, 1200), comicDecodeSize(PageSize(800, 1200), phone, ComicScaleType.FIT_SCREEN))
        // Fit screen: 2000×3000 × 0.54.
        assertEquals(PageSize(1080, 1620), comicDecodeSize(PageSize(2000, 3000), phone, ComicScaleType.FIT_SCREEN))
        // Original: capped at 1.5 screens on each side, aspect kept (width 1620 limits).
        assertEquals(PageSize(1620, 2430), comicDecodeSize(PageSize(4000, 6000), phone, ComicScaleType.ORIGINAL))
        // Fit width on a very tall page: the 1.5× height cap wins.
        assertEquals(PageSize(720, 3600), comicDecodeSize(PageSize(1000, 5000), phone, ComicScaleType.FIT_WIDTH))
    }

    @Test fun decodeSizeIsCappedAt4096() {
        val tablet = PageSize(3000, 3000)
        val size = comicDecodeSize(PageSize(9000, 9000), tablet, ComicScaleType.ORIGINAL)
        assertEquals(PageSize(4096, 4096), size)
    }

    @Test fun unknownPagesDecodeIntoTheViewport() {
        assertEquals(phone, comicDecodeSize(null, phone, ComicScaleType.FIT_SCREEN))
        assertEquals(phone, comicDecodeSize(PageSize(0, 10), phone, ComicScaleType.FIT_WIDTH))
    }

    @Test fun preloadThreeAheadOneBehindNearestFirst() {
        assertEquals(listOf(6, 7, 8, 4), comicPreloadWindow(5, 100))
        assertEquals(listOf(1, 2, 3), comicPreloadWindow(0, 100))
        assertEquals(listOf(98), comicPreloadWindow(99, 100))
        assertEquals(listOf(99, 97), comicPreloadWindow(98, 100))
        assertEquals(emptyList<Int>(), comicPreloadWindow(0, 1))
        assertEquals(emptyList<Int>(), comicPreloadWindow(0, 0))
        assertEquals(listOf(3, 1, 0), comicPreloadWindow(2, 4, ahead = 1, behind = 2))
    }

    @Test fun memoryCacheIsAQuarterOfTheHeapClassAtMost128Mb() {
        assertEquals(32L * 1024 * 1024, comicMemoryCacheBytes(128))
        assertEquals(128L * 1024 * 1024, comicMemoryCacheBytes(512))
        assertEquals(128L * 1024 * 1024, comicMemoryCacheBytes(1024))
    }
}
