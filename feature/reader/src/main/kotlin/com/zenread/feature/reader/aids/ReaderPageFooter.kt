package com.zenread.feature.reader.aids

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zenread.core.model.ReaderClock
import com.zenread.feature.reader.R
import com.zenread.reader.engine.ReaderEvent
import kotlin.math.roundToInt

/**
 * The page's bottom margin while the menu is hidden: the clock (optional), the chapter title,
 * the reading-aids [progress] text (optional; read only here) and the page counter. Text in the page's own
 * colour, so it follows the reading theme. Horizontal display cutouts (landscape) are avoided.
 */
@Composable
internal fun ReaderPageFooter(
    location: ReaderEvent.Relocated?,
    fixedLayout: Boolean,
    color: Color,
    progress: () -> String?,
    clock: ReaderClock,
    modifier: Modifier = Modifier,
) {
    if (location == null) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
    ) {
        if (clock != ReaderClock.OFF) {
            FooterClock(clock, color)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = location.chapterTitle.orEmpty(),
            color = color,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        val counter = when {
            // One section per page: show the page within the whole book.
            fixedLayout && location.sections > 0 -> "${location.section} / ${location.sections}"
            location.chapterPages > 0 -> "${location.chapterPage} / ${location.chapterPages}"
            else -> "${(location.fraction * 100).roundToInt()}%"
        }
        Text(
            text = listOfNotNull(progress(), counter).distinct().joinToString(" · "),
            color = color,
            fontSize = 11.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun FooterClock(clock: ReaderClock, color: Color) {
    val time = rememberClockText()
    val battery = rememberBatteryPercent(enabled = clock == ReaderClock.TIME_AND_BATTERY)
    val batteryLabel = battery?.let { stringResource(R.string.reading_aids_battery, it) }
    Text(
        text = listOfNotNull(time, battery?.let { "$it%" }).joinToString(" · "),
        color = color,
        fontSize = 11.sp,
        maxLines = 1,
        modifier = Modifier.semantics {
            contentDescription = listOfNotNull(time, batteryLabel).joinToString(", ")
        },
    )
}
