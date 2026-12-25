// Row layout (feed icon, "feed · time" overline, title, two-line summary, trailing thumbnail; long
// press opens an action menu) follows Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: app/src/main/java/com/capyreader/app/ui/articles/{ArticleRow,FaviconBadge}.kt. Rewritten
// on Material 3 SwipeToDismissBox instead of Capy's me.saket.swipe; no code was copied verbatim.
package com.zenread.feature.feeds.list

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.feature.feeds.R
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * One feed item. Swipe left: mark read (or unread in the read list); swipe right: save to the
 * shelf (docs/feeds.md §9). Long press: mark everything above read, the same two actions, and
 * unsubscribe from the item's feed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FeedItemCard(
    item: FeedItemRow,
    now: Long,
    fetching: Boolean,
    onOpen: () -> Unit,
    onToggleRead: () -> Unit,
    onSave: () -> Unit,
    onMarkAbove: (() -> Unit)?,
    onUnsubscribe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // Not rememberSwipeToDismissBoxState(): that one is saveable, so a LazyColumn would restore an
    // item that left the list mid-dismissal as already dismissed, and SwipeToDismissBox calls
    // onDismiss again for the restored value (seen as an item toggling read state by itself).
    val state = remember(item.id) { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, positionalThreshold = { it * SWIPE_THRESHOLD }) }
    // Whether letting go now would act; felt as a tick and shown by the icon growing.
    var width by remember { mutableIntStateOf(0) }
    var armed by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(state) {
        // No offset before the first layout.
        snapshotFlow { width > 0 && abs(runCatching { state.requireOffset() }.getOrDefault(0f)) >= width * SWIPE_THRESHOLD }
            .collect { now ->
                if (now) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                armed = now
            }
    }
    var menu by remember { mutableStateOf(false) }
    val read = item.seenAt != null
    val fetchingLabel = stringResource(R.string.feeds_fetching_full_text)
    SwipeToDismissBox(
        state = state,
        modifier = modifier.onSizeChanged { width = it.width },
        backgroundContent = { SwipeBackground(state.dismissDirection, read, armed) },
        onDismiss = { direction ->
            when (direction) {
                SwipeToDismissBoxValue.EndToStart -> onToggleRead()
                SwipeToDismissBoxValue.StartToEnd -> onSave()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch { state.reset() }
        },
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Box {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = onOpen,
                            onLongClick = { menu = true }, // vibrates by itself
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FeedIcon(item.feedIconUrl, item.feedTitle, size = 16)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                item.feedTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                " · " + relativeTimeText(RelativeTime.of(item.publishedAt, now)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            if (fetching) {
                                Spacer(Modifier.width(6.dp))
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp).semantics { contentDescription = fetchingLabel },
                                    strokeWidth = 1.5.dp,
                                )
                            }
                            if (item.savedBookId != null) {
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Rounded.Bookmark,
                                    contentDescription = stringResource(R.string.feeds_item_saved),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (read) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val summary = item.aiSummary ?: item.summary
                        if (!summary.isNullOrBlank()) {
                            Text(
                                summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (!item.imageUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.imageUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .size(72.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (onMarkAbove != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.feeds_mark_above_read)) },
                            leadingIcon = { Icon(Icons.Rounded.VerticalAlignTop, null) },
                            onClick = { menu = false; onMarkAbove() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(if (read) R.string.feeds_mark_unread else R.string.feeds_mark_read)) },
                        leadingIcon = { Icon(if (read) Icons.Rounded.MarkEmailUnread else Icons.Rounded.DoneAll, null) },
                        onClick = { menu = false; onToggleRead() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.feeds_save_to_shelf)) },
                        leadingIcon = { Icon(Icons.Rounded.LibraryAdd, null) },
                        onClick = { menu = false; onSave() },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.feeds_item_unsubscribe, item.feedTitle), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Rounded.RssFeed, null) },
                        onClick = { menu = false; onUnsubscribe() },
                    )
                }
            }
        }
    }
}

/** Fraction of the row width a swipe must pass to act. */
private const val SWIPE_THRESHOLD = 0.35f

@Composable
private fun SwipeBackground(direction: SwipeToDismissBoxValue, read: Boolean, armed: Boolean) {
    val (color, onColor) = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        SwipeToDismissBoxValue.Settled -> Color.Transparent to Color.Transparent
    }
    Box(
        Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp),
        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> SwipeLabel(
                Icons.Rounded.LibraryAdd,
                stringResource(R.string.feeds_save_to_shelf),
                onColor,
                armed,
            )
            SwipeToDismissBoxValue.EndToStart -> SwipeLabel(
                if (read) Icons.Rounded.MarkEmailUnread else Icons.Rounded.DoneAll,
                stringResource(if (read) R.string.feeds_mark_unread else R.string.feeds_mark_read),
                onColor,
                armed,
            )
            SwipeToDismissBoxValue.Settled -> Unit
        }
    }
}

@Composable
private fun SwipeLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color, armed: Boolean) {
    val scale by animateFloatAsState(if (armed) 1.25f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "swipe-icon")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale })
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/** A feed's icon, or its first letter on a tinted square when there is none (or it fails). */
@Composable
internal fun FeedIcon(url: String?, title: String, size: Int) {
    var failed by remember(url) { mutableStateOf(false) }
    val shape = RoundedCornerShape((size / 4).dp)
    if (!url.isNullOrBlank() && !failed) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { failed = true },
            modifier = Modifier.size(size.dp).clip(shape),
        )
    } else {
        Box(
            Modifier.size(size.dp).clip(shape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title.trim().take(1).uppercase(),
                style = if (size >= 32) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun relativeTimeText(time: RelativeTime): String = when (time) {
    RelativeTime.JustNow -> stringResource(R.string.feeds_time_just_now)
    is RelativeTime.Minutes -> pluralStringResource(R.plurals.feeds_time_minutes, time.count, time.count)
    is RelativeTime.Hours -> pluralStringResource(R.plurals.feeds_time_hours, time.count, time.count)
    is RelativeTime.Days -> pluralStringResource(R.plurals.feeds_time_days, time.count, time.count)
    is RelativeTime.Date -> remember(time.epochMillis) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time.epochMillis)) }
}
