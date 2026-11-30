package com.zenread.reader.comic.render

import com.zenread.reader.comic.ComicPage

/**
 * Coil data for a whole page of a comic, read with [com.zenread.reader.comic.ComicSource.open].
 * [sourceKey] names a source attached to [ComicImageLoader]; the page's identity is its name.
 */
data class ComicPageRef(val sourceKey: String, val page: ComicPage)

/**
 * Coil data for a horizontal band (source rows `[top, bottom)`) of a page, decoded from the
 * page's extracted file with `BitmapRegionDecoder` at 1/[sampleSize] (docs/comic-reader.md §5.3).
 */
data class ComicStripRef(
    val sourceKey: String,
    val page: ComicPage,
    val top: Int,
    val bottom: Int,
    val sampleSize: Int,
)

/**
 * The largest power-of-two sample size that still decodes a [pageWidth]-wide page at least
 * [targetWidth] wide (BitmapRegionDecoder only samples by whole factors).
 */
fun comicStripSampleSize(pageWidth: Int, targetWidth: Int): Int {
    if (pageWidth <= 0 || targetWidth <= 0) return 1
    var sample = 1
    while (pageWidth / (sample * 2) >= targetWidth) sample *= 2
    return sample
}

/** Mime type from the file name's extension; null lets the decoder sniff the header. */
internal fun comicMimeType(name: String): String? =
    when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        "heic", "heif" -> "image/heif"
        "jxl" -> "image/jxl"
        "svg" -> "image/svg+xml"
        else -> null
    }
