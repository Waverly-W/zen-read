package com.zenread.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.designsystem.motion.rememberLastNonNull
import kotlin.math.roundToInt

/**
 * "Back to 42%" over the page after a jump made with the menu closed (contents, search hit,
 * note). Turning pages after the jump has landed removes it; see [ReturnPointTracker].
 */
@Composable
internal fun ReturnChip(
    point: ReturnPoint?,
    visible: Boolean,
    onReturn: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** The button text for a point; defaults to "Back to 42%". */
    label: @Composable (ReturnPoint) -> String = { stringResource(R.string.reader_return, (it.fraction * 100).roundToInt()) },
) {
    AnimatedVisibility(
        visible = visible && point != null,
        enter = ZenMotion.popIn,
        exit = ZenMotion.popOut,
        modifier = modifier,
    ) {
        val shown = rememberLastNonNull(point) ?: return@AnimatedVisibility
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                TextButton(onClick = onReturn) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        label(shown),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.reader_return_dismiss), modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/**
 * PDF: shown while the page is zoomed in, to go back to the whole page in one tap (pinching
 * back in also works).
 */
@Composable
internal fun WholePageChip(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = ZenMotion.popIn,
        exit = ZenMotion.popOut,
        modifier = modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
        ) {
            TextButton(onClick = onClick, modifier = Modifier.padding(horizontal = 4.dp)) {
                Icon(Icons.Rounded.ZoomOutMap, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.reader_pdf_whole_page), modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}
