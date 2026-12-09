package com.zenread.feature.feeds.list

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.data.FeedActivity

/**
 * A small pill saying what runs in the background — 「正在更新订阅 3/12」 or 「正在抓取全文 2/8」 —
 * with a determinate bar (docs/feeds.md §9). It replaces the pull-to-refresh spinner: the list
 * stays usable, nothing spins, and it disappears when the work ends.
 */
@Composable
internal fun FeedActivityIndicator(activity: FeedActivity?, modifier: Modifier = Modifier) {
    // Keeps the last value while the pill fades out.
    var shown by remember { mutableStateOf(activity) }
    if (activity != null) shown = activity
    AnimatedVisibility(
        visible = activity != null,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
    ) {
        val current = shown ?: return@AnimatedVisibility
        val label = when (current) {
            is FeedActivity.Refreshing -> stringResource(R.string.feeds_activity_refreshing, current.done, current.total)
            is FeedActivity.FetchingFullText -> stringResource(R.string.feeds_activity_full_text, current.done, current.total)
        }
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shadowElevation = 2.dp,
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(
                    progress = { if (current.total > 0) current.done.toFloat() / current.total else 0f },
                    modifier = Modifier.width(48.dp),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    trackColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.2f),
                    drawStopIndicator = {},
                )
            }
        }
    }
}
