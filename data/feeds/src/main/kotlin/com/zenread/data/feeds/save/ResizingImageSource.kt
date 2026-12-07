/*
 * Down-sampling follows the usual Android approach (decode bounds, power-of-two inSampleSize,
 * then an exact scale), as in Coil's DecodeUtils.calculateInSampleSize; no code is copied.
 */
package com.zenread.data.feeds.save

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.zenread.data.feeds.article.ArticleEpub
import com.zenread.data.feeds.article.ImageSource
import com.zenread.data.feeds.article.OkHttpImageSource
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt
import okhttp3.OkHttpClient

/** Pure decisions of [ResizingImageSource], unit-tested on the JVM. */
internal object ImageScaling {
    const val MAX_DIMENSION = 1600
    const val JPEG_QUALITY = 85

    enum class Kind {
        /** JPEG, PNG, WebP: scaled when larger than [MAX_DIMENSION]. */
        RASTER,

        /** GIF (may be animated) and SVG: kept as they are. */
        KEEP,

        /** AVIF, HEIC: not EPUB media types, re-encoded as JPEG. */
        CONVERT,

        /** Anything else: decoded if Android can, else dropped (the image becomes a link). */
        UNKNOWN,
    }

    fun classify(bytes: ByteArray): Kind {
        if (isHeifOrAvif(bytes)) return Kind.CONVERT
        return when (ArticleEpub.ImageType.sniff(bytes)) {
            ArticleEpub.ImageType.JPEG, ArticleEpub.ImageType.PNG, ArticleEpub.ImageType.WEBP -> Kind.RASTER
            ArticleEpub.ImageType.GIF, ArticleEpub.ImageType.SVG -> Kind.KEEP
            null -> Kind.UNKNOWN
        }
    }

    /** ISO BMFF `ftyp` box with an AVIF or HEIF brand. */
    fun isHeifOrAvif(b: ByteArray): Boolean {
        if (b.size < 12) return false
        if (String(b, 4, 4, Charsets.US_ASCII) != "ftyp") return false
        return String(b, 8, 4, Charsets.US_ASCII) in HEIF_BRANDS
    }

    private val HEIF_BRANDS = setOf("avif", "avis", "heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")

    fun needsScaling(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Boolean =
        max(width, height) > maxDimension

    /** Largest power of two that keeps the longer side at or above [maxDimension]. */
    fun sampleSize(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Int {
        var sample = 1
        val longer = max(width, height)
        while (longer / (sample * 2) >= maxDimension) sample *= 2
        return sample
    }

    /** Size that fits [width] × [height] into [maxDimension] keeping the aspect ratio. */
    fun fit(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Pair<Int, Int> {
        val longer = max(width, height)
        if (longer <= maxDimension) return width to height
        val scale = maxDimension.toDouble() / longer
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }
}

/**
 * The [ImageSource] for saving articles on Android (docs/feeds.md §6.4): downloads with
 * [OkHttpImageSource], scales images whose longer side exceeds 1600 px and re-encodes them as
 * JPEG quality 85 (PNG when they have transparency), keeps GIF and SVG as they are, and converts
 * AVIF / HEIC to JPEG (decodable on Android 9+ for HEIC and 12+ for AVIF; older systems link them).
 */
@Singleton
class ResizingImageSource internal constructor(
    private val download: ImageSource,
    private val maxDimension: Int = ImageScaling.MAX_DIMENSION,
) : ImageSource {
    /** Large originals are downloaded and scaled down; the result must still fit [ArticleEpub.MAX_IMAGE_BYTES]. */
    @Inject
    constructor(client: OkHttpClient) : this(OkHttpImageSource(client, MAX_DOWNLOAD_BYTES))

    override fun fetch(url: String, referer: String): ByteArray? {
        val bytes = download.fetch(url, referer) ?: return null
        return try {
            when (ImageScaling.classify(bytes)) {
                ImageScaling.Kind.KEEP -> bytes
                ImageScaling.Kind.RASTER -> scale(bytes, always = false)
                ImageScaling.Kind.CONVERT, ImageScaling.Kind.UNKNOWN -> scale(bytes, always = true)
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Re-encodes when [always], too large in pixels or (rarely) in bytes; otherwise returns [bytes]. */
    private fun scale(bytes: ByteArray, always: Boolean): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return if (always) null else bytes
        val tooLarge = ImageScaling.needsScaling(width, height, maxDimension)
        if (!always && !tooLarge && bytes.size <= ArticleEpub.MAX_IMAGE_BYTES) return bytes

        val options = BitmapFactory.Options().apply {
            inSampleSize = ImageScaling.sampleSize(width, height, maxDimension)
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return if (always) null else bytes
        val (w, h) = ImageScaling.fit(decoded.width, decoded.height, maxDimension)
        val scaled = if (w != decoded.width || h != decoded.height) Bitmap.createScaledBitmap(decoded, w, h, true) else decoded
        try {
            val out = ByteArrayOutputStream()
            val format = if (scaled.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            if (!scaled.compress(format, ImageScaling.JPEG_QUALITY, out)) return null
            return out.toByteArray()
        } finally {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    private companion object {
        const val MAX_DOWNLOAD_BYTES = 20L * 1024 * 1024
    }
}
