package com.zenread.feature.reader.aids

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.zenread.core.model.ProgressInfo
import com.zenread.feature.reader.R
import kotlin.math.roundToInt

/**
 * The native comic reader's reading aid (docs/reading-aids.md §1.4): pages left for "time" and
 * "pages" (a comic page takes very different times to read), percent for "percent".
 * [page] is 0-based.
 */
@Composable
internal fun comicPagesLeft(info: ProgressInfo?, page: Int, pageCount: Int): String? {
    val resources = LocalResources.current
    if (pageCount <= 0) return null
    return when (info) {
        ProgressInfo.TIME_LEFT, ProgressInfo.PAGES_LEFT -> {
            val left = (pageCount - 1 - page).coerceAtLeast(0)
            resources.getQuantityString(R.plurals.reading_aids_pages_left, left, left)
        }
        ProgressInfo.PERCENT -> "${((page + 1) * 100f / pageCount).roundToInt()}%"
        ProgressInfo.OFF, null -> null
    }
}
