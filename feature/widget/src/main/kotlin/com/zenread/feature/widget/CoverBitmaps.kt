package com.zenread.feature.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.graphics.scale
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Book covers for widgets. Widget bitmaps are parcelled to the launcher with every update, and
 * the whole RemoteViews has a size cap, so covers are downsampled to at most
 * [MAX_WIDTH] × [MAX_HEIGHT] (about 350 KB as ARGB_8888). Call off the main thread.
 */
internal object CoverBitmaps {
    const val MAX_WIDTH = 240
    const val MAX_HEIGHT = 360

    /** The last decoded cover; the continue-reading widget usually redraws the same book. */
    private var cached: Pair<String, Bitmap>? = null

    @Synchronized
    fun load(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        val key = "$path:${file.lastModified()}:${file.length()}"
        cached?.let { (k, bitmap) -> if (k == key) return bitmap }
        val bitmap = decode(file) ?: return null
        cached = key to bitmap
        return bitmap
    }

    private fun decode(file: File): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.path, options)?.let(::fit)
        }
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "Cover too large for a widget", e)
        null
    }

    /** Largest power of two that keeps the decoded image at least the target size. */
    internal fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= MAX_WIDTH && height / (sample * 2) >= MAX_HEIGHT) sample *= 2
        return sample
    }

    /** Scales down to fit the target box, keeping the aspect ratio. */
    private fun fit(bitmap: Bitmap): Bitmap {
        val scale = min(MAX_WIDTH.toFloat() / bitmap.width, MAX_HEIGHT.toFloat() / bitmap.height)
        if (scale >= 1f) return bitmap
        val w = max(1, (bitmap.width * scale).roundToInt())
        val h = max(1, (bitmap.height * scale).roundToInt())
        val scaled = bitmap.scale(w, h)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private const val TAG = "WidgetCover"
}
