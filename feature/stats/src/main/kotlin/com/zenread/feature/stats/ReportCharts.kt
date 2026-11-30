package com.zenread.feature.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zenread.data.stats.ModeTotal

/**
 * Bars for the yearly report (months, hours, weekdays). With [stacked], reading sits at the
 * bottom and listening on top, as in [DailyBarChart]; otherwise each bar is one primary block
 * of the total. Labels that would overlap the previous one are skipped. Tapping selects a bar.
 */
@Composable
internal fun ReportBarChart(
    bars: List<ModeTotal>,
    labels: List<String?>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    stacked: Boolean = true,
    height: Dp = 160.dp,
) {
    val colors = chartColors()
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label)
    val resources = LocalResources.current
    val scaleMs = remember(bars) { niceScale(bars.maxOfOrNull { it.totalMs } ?: 0) }
    val scaleLabel = resources.formatDuration(scaleMs)

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { contentDescription = description }
            .pointerInput(bars) {
                detectTapGestures { offset ->
                    if (bars.isEmpty()) return@detectTapGestures
                    onSelect((offset.x / (size.width.toFloat() / bars.size)).toInt().coerceIn(0, bars.lastIndex))
                }
            },
    ) {
        if (bars.isEmpty()) return@Canvas
        val labelHeight = 20.dp.toPx()
        val top = 16.dp.toPx()
        val chartBottom = size.height - labelHeight
        val chartHeight = chartBottom - top
        val slot = size.width / bars.size
        val barWidth = minOf(slot * 0.62f, 28.dp.toPx())
        val radius = minOf(barWidth / 2, 6.dp.toPx())

        drawLine(
            colors.grid,
            Offset(0f, top),
            Offset(size.width, top),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
        )
        drawText(measurer, scaleLabel, Offset(0f, 0f), labelStyle)
        drawLine(colors.grid, Offset(0f, chartBottom), Offset(size.width, chartBottom), strokeWidth = 1.dp.toPx())

        var labelEnd = Float.NEGATIVE_INFINITY
        bars.forEachIndexed { index, bar ->
            val centerX = slot * index + slot / 2
            val left = centerX - barWidth / 2
            val alpha = if (selected != null && selected != index) 0.5f else 1f
            if (bar.totalMs <= 0) {
                val stub = 3.dp.toPx()
                drawRoundRect(colors.empty, Offset(left, chartBottom - stub), Size(barWidth, stub), CornerRadius(stub / 2))
            } else {
                val total = (bar.totalMs.toFloat() / scaleMs * chartHeight).coerceAtLeast(3.dp.toPx())
                val readHeight = if (stacked) total * bar.readMs / bar.totalMs else total
                val barTop = chartBottom - total
                val shape = Path().apply {
                    addRoundRect(
                        RoundRect(
                            left, barTop, left + barWidth, chartBottom,
                            topLeftCornerRadius = CornerRadius(radius),
                            topRightCornerRadius = CornerRadius(radius),
                        ),
                    )
                }
                clipPath(shape) {
                    drawRect(colors.listen.copy(alpha = alpha), Offset(left, barTop), Size(barWidth, total - readHeight))
                    drawRect(colors.read.copy(alpha = alpha), Offset(left, chartBottom - readHeight), Size(barWidth, readHeight))
                }
            }
            labels.getOrNull(index)?.let { text ->
                val layout = measurer.measure(text, labelStyle)
                val x = (centerX - layout.size.width / 2).coerceIn(0f, size.width - layout.size.width)
                if (x >= labelEnd + 4.dp.toPx()) {
                    drawText(layout, topLeft = Offset(x, chartBottom + 4.dp.toPx()))
                    labelEnd = x + layout.size.width
                }
            }
        }
    }
}
