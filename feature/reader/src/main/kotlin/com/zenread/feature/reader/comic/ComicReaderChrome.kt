package com.zenread.feature.reader.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.feature.reader.R
import com.zenread.feature.reader.ReturnPoint
import com.zenread.feature.reader.progressLabel
import com.zenread.feature.reader.rememberLastNonNull

/**
 * The comic reader's menu (docs/comic-reader.md §11): top bar with back, title, bookmark and
 * reading mode; bottom card with the page number, the progress bar (reversed for right-to-left
 * reading) and the settings button. No AI, search, translation or read-aloud.
 */
@Composable
internal fun ComicReaderChrome(
    visible: Boolean,
    title: String,
    bookmarked: Boolean,
    onToggleBookmark: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    page: Int,
    pageCount: Int,
    rightToLeft: Boolean,
    onSeek: (Float) -> Unit,
    returnPoint: ReturnPoint?,
    onReturn: () -> Unit,
    /** Reading aids: "12 pages left" after the page number; null hides it. */
    pagesLeft: String? = null,
    /** Whether the current page is zoomed in; picks the zoom button's icon. Read only by the button. */
    zoomed: (() -> Boolean)? = null,
    /** One-tap zoom in / back to the whole page (paged modes); hidden when null. */
    onToggleZoom: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = ZenMotion.enterFromTop,
            exit = ZenMotion.exitToTop,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.reader_back))
                    }
                },
                actions = {
                    IconToggleButton(checked = bookmarked, onCheckedChange = { onToggleBookmark() }) {
                        Icon(
                            if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            stringResource(if (bookmarked) R.string.reader_bookmark_remove else R.string.reader_bookmark_add),
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.AutoStories, stringResource(R.string.comic_reading_mode))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = ZenMotion.enterFromBottom,
            exit = ZenMotion.exitToBottom,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(
                Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(16.dp),
            ) {
                PageCard(
                    page = page,
                    pageCount = pageCount,
                    rightToLeft = rightToLeft,
                    onSeek = onSeek,
                    onOpenSettings = onOpenSettings,
                    returnPoint = returnPoint,
                    onReturn = onReturn,
                    pagesLeft = pagesLeft,
                    zoomed = zoomed,
                    onToggleZoom = onToggleZoom,
                )
            }
        }
    }
}

@Composable
private fun PageCard(
    page: Int,
    pageCount: Int,
    rightToLeft: Boolean,
    onSeek: (Float) -> Unit,
    onOpenSettings: () -> Unit,
    returnPoint: ReturnPoint?,
    onReturn: () -> Unit,
    pagesLeft: String? = null,
    zoomed: (() -> Boolean)? = null,
    onToggleZoom: (() -> Unit)? = null,
) {
    // Follow the reader while idle; show the page under the thumb while dragging.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shownPage = dragging?.let { ComicReading.pageAt(it, pageCount) } ?: page
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = progressLabel("${shownPage + 1} / $pageCount", pagesLeft, dragging != null),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(visible = returnPoint != null, enter = ZenMotion.popIn, exit = ZenMotion.popOut) {
                    val point = rememberLastNonNull(returnPoint)
                    TextButton(onClick = onReturn) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.comic_return, ComicReading.pageAt(point?.fraction ?: 0f, pageCount) + 1))
                    }
                }
                if (onToggleZoom != null) {
                    val isZoomed = zoomed?.invoke() == true
                    IconButton(onClick = onToggleZoom) {
                        Icon(
                            if (isZoomed) Icons.Rounded.ZoomOut else Icons.Rounded.ZoomIn,
                            stringResource(if (isZoomed) R.string.comic_zoom_out else R.string.comic_zoom_in),
                        )
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Rounded.Tune, stringResource(R.string.comic_reading_mode))
                }
            }
            if (pageCount > 1) {
                // A right-to-left comic starts at the right end of the bar.
                val direction = if (rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    ZenSlider(
                        value = dragging ?: ComicReading.fraction(page, pageCount),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let(onSeek)
                            dragging = null
                        },
                        modifier = Modifier.padding(end = 12.dp),
                    )
                }
            }
        }
    }
}
