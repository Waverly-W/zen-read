package com.zenread.reader.comic.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import com.zenread.core.model.ComicScaleType
import com.zenread.reader.comic.PageSize
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [ContentScale] for a page that may have been decoded smaller than it is (§5.2): the scale is
 * computed from the page's [original] size with [comicFitScale], then corrected for the decoded
 * bitmap's size, so ORIGINAL still means one page pixel per screen pixel. Sub-sampled pages are
 * reported at full size, where the correction is 1.
 */
internal data class ComicZoomContentScale(
    val scaleType: ComicScaleType,
    val original: PageSize?,
) : ContentScale {
    override fun computeScaleFactor(srcSize: Size, dstSize: Size): ScaleFactor {
        if (srcSize.width <= 0f || srcSize.height <= 0f || dstSize.width <= 0f || dstSize.height <= 0f) {
            return ScaleFactor(1f, 1f)
        }
        // Ignore a known size whose shape doesn't match what was decoded (e.g. EXIF rotation).
        val page = original?.takeIf {
            it.width > 0 && it.height > 0 &&
                abs(it.width / it.height.toFloat() - srcSize.width / srcSize.height) <= 0.02f * (srcSize.width / srcSize.height)
        }
        val pageW = page?.width?.toFloat() ?: srcSize.width
        val pageH = page?.height?.toFloat() ?: srcSize.height
        val fit = comicFitScale(
            scaleType,
            PageSize(pageW.roundToInt(), pageH.roundToInt()),
            PageSize(dstSize.width.roundToInt(), dstSize.height.roundToInt()),
        )
        return ScaleFactor(fit.x * pageW / srcSize.width, fit.y * pageH / srcSize.height)
    }
}
