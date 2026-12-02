package com.zenread.feature.reader.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ComicTapAction
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme
import com.zenread.feature.reader.R
import com.zenread.reader.comic.ComicTapZones
import com.zenread.reader.comic.comicTapAction
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The tap zones drawn over the page (docs/comic-reader.md §8.1): shown the first time a comic
 * opens and after the zones change. Any tap dismisses it and turns no page.
 */
@Composable
internal fun ComicTapHint(
    scheme: ComicTapScheme,
    invert: ComicTapInvert,
    rightToLeft: Boolean,
    onDismiss: () -> Unit,
) {
    val regions = ComicTapZones.regions(scheme, invert, rightToLeft)
    val menuAt = menuLabelPosition(scheme, invert, rightToLeft)
    val prevColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)
    val nextColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) {
        val width = maxWidth
        val height = maxHeight
        regions.forEach { region ->
            val color = when (region.action) {
                ComicTapAction.PREV -> prevColor
                ComicTapAction.NEXT -> nextColor
                ComicTapAction.MENU -> Color.Transparent
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .offset(x = width * region.left, y = height * region.top)
                    .size(width = width * (region.right - region.left), height = height * (region.bottom - region.top))
                    .background(color),
            ) {
                ZoneLabel(region.action)
            }
        }
        if (menuAt != null) {
            // Centred on the menu point, whatever the label's size.
            Layout(content = { ZoneLabel(ComicTapAction.MENU) }) { measurables, constraints ->
                val placeable = measurables.single().measure(Constraints(maxWidth = constraints.maxWidth))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(
                        (menuAt.first * constraints.maxWidth - placeable.width / 2f).roundToInt(),
                        (menuAt.second * constraints.maxHeight - placeable.height / 2f).roundToInt(),
                    )
                }
            }
        }
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = 32.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                // The gestures the zones do not show: swipe, double tap and pinch (§8.2).
                Text(
                    stringResource(R.string.comic_gesture_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(R.string.comic_tap_hint),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ZoneLabel(action: ComicTapAction) {
    Text(
        text = stringResource(
            when (action) {
                ComicTapAction.PREV -> R.string.comic_tap_prev
                ComicTapAction.NEXT -> R.string.comic_tap_next
                ComicTapAction.MENU -> R.string.comic_tap_menu
            },
        ),
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(8.dp),
    )
}

/**
 * Where to write "Menu": the point of a coarse grid that opens the menu and lies nearest the
 * screen centre (the menu is whatever the regions leave over). Null when nothing is menu.
 */
internal fun menuLabelPosition(scheme: ComicTapScheme, invert: ComicTapInvert, rightToLeft: Boolean): Pair<Float, Float>? {
    val steps = 12
    var best: Pair<Float, Float>? = null
    var bestDistance = Float.MAX_VALUE
    for (i in 0 until steps) {
        for (j in 0 until steps) {
            val x = (i + 0.5f) / steps
            val y = (j + 0.5f) / steps
            if (comicTapAction(x, y, scheme, invert, rightToLeft, chromeVisible = false) != ComicTapAction.MENU) continue
            val distance = hypot(x - 0.5f, y - 0.5f)
            if (distance < bestDistance) {
                bestDistance = distance
                best = x to y
            }
        }
    }
    return best
}
