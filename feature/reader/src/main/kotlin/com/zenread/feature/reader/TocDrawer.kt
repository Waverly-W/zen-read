package com.zenread.feature.reader

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.TocItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Contents, notes and bookmarks of the open book, in a panel that slides in from the start edge
 * over the page (docs/toc-drawer.md). Closed by the scrim, a swipe towards the edge or Back.
 */
@Composable
internal fun TocDrawer(
    visible: Boolean,
    title: String,
    items: List<TocItem>,
    currentHref: String?,
    fraction: Float?,
    annotations: List<Annotation>,
    onSelect: (TocItem) -> Unit,
    onOpenAnnotation: (Annotation) -> Unit,
    onDismiss: () -> Unit,
    /** Redoes the chapters of a book made from a TXT; null for other books. */
    onRechapter: (() -> Unit)? = null,
) {
    // Expanded entries, kept between openings while the book is open; null until first shown.
    var expanded by rememberSaveable(items) { mutableStateOf<Set<String>?>(null) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // +1 when the panel hides towards negative x (the left edge), -1 in right-to-left layouts.
    val towardsEdge = if (rtl) 1 else -1

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidth = when {
            maxWidth < 600.dp -> min(maxWidth * 0.85f, 360.dp)
            maxWidth < 840.dp -> 360.dp
            else -> 400.dp
        }
        // Phone landscape: denser rows so more of the contents fit.
        val compact = maxHeight < 480.dp

        // How far the panel is pulled towards its edge (by a swipe or a predictive Back).
        var pulled by remember { mutableFloatStateOf(0f) }
        val widthPx = with(LocalDensity.current) { panelWidth.toPx() }
        val scrim = MaterialTheme.colorScheme.scrim
        AnimatedVisibility(visible = visible, enter = ZenMotion.appear, exit = ZenMotion.disappear) {
            Box(
                Modifier
                    .fillMaxSize()
                    // Lets the page through as the panel is pulled away.
                    .drawBehind { drawRect(scrim, alpha = 0.32f * (1f - pulled / widthPx).coerceIn(0f, 1f)) }
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            )
        }
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.TopStart),
            enter = ZenMotion.enterFromSide(towardsEdge),
            exit = ZenMotion.exitToSide(towardsEdge),
        ) {
            // It leaves from where it was let go; the next opening starts in place.
            DisposableEffect(Unit) { onDispose { pulled = 0f } }
            val scope = rememberCoroutineScope()
            PredictiveBackHandler(enabled = visible) { progress ->
                try {
                    progress.collect { event -> pulled = event.progress * widthPx * 0.3f }
                    onDismiss()
                } catch (e: CancellationException) {
                    pulled = 0f
                    throw e
                }
            }
            val tocLabel = stringResource(R.string.reader_toc)
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(panelWidth)
                    .offset { IntOffset((pulled * towardsEdge).roundToInt(), 0) }
                    .draggable(
                        orientation = Orientation.Horizontal,
                        state = rememberDraggableState { delta ->
                            pulled = (pulled + delta * towardsEdge).coerceIn(0f, widthPx)
                        },
                        onDragStopped = { velocity ->
                            if (pulled > widthPx * 0.3f || velocity * towardsEdge > 800f) {
                                onDismiss()
                            } else {
                                scope.launch { animate(pulled, 0f) { value, _ -> pulled = value } }
                            }
                        },
                    )
                    .semantics { paneTitle = tocLabel },
                shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 6.dp,
            ) {
                DrawerContent(
                    title = title,
                    items = items,
                    currentHref = currentHref,
                    fraction = fraction,
                    annotations = annotations,
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    compact = compact,
                    onSelect = onSelect,
                    onOpenAnnotation = onOpenAnnotation,
                    onRechapter = onRechapter,
                )
            }
        }
    }
}

@Composable
private fun DrawerContent(
    title: String,
    items: List<TocItem>,
    currentHref: String?,
    fraction: Float?,
    annotations: List<Annotation>,
    expanded: Set<String>?,
    onExpandedChange: (Set<String>) -> Unit,
    compact: Boolean,
    onSelect: (TocItem) -> Unit,
    onOpenAnnotation: (Annotation) -> Unit,
    onRechapter: (() -> Unit)?,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val marks = remember(annotations) { annotations.filter { it.type != AnnotationType.BOOKMARK } }
    val bookmarks = remember(annotations) { annotations.filter { it.type == AnnotationType.BOOKMARK } }
    val bottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Start),
            ),
    ) {
        if (title.isNotBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = if (compact) 8.dp else 16.dp, bottom = 4.dp),
            )
        }
        PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
            listOf(
                R.string.reader_toc,
                R.string.reader_tab_notes,
                R.string.reader_tab_bookmarks,
            ).forEachIndexed { index, label ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(label)) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val motion = MaterialTheme.motionScheme
            AnimatedContent(tab, transitionSpec = { ZenMotion.fadeThrough(motion) }, label = "drawer-tab") { shown ->
                when (shown) {
                    0 -> Column {
                        Box(Modifier.weight(1f)) {
                            val listBottom = if (onRechapter == null) bottom else 0.dp
                            ContentsTree(items, currentHref, fraction, expanded, onExpandedChange, compact, listBottom, onSelect)
                        }
                        if (onRechapter != null) RechapterButton(onRechapter, bottom)
                    }
                    1 -> AnnotationList(marks, R.string.reader_notes_empty, bottom, onOpenAnnotation)
                    else -> AnnotationList(bookmarks, R.string.reader_bookmarks_empty, bottom, onOpenAnnotation)
                }
            }
        }
    }
}

/** Under the contents, where a wrong split is noticed (docs/txt-chapters.md). */
@Composable
private fun RechapterButton(onClick: () -> Unit, bottomPadding: Dp) {
    HorizontalDivider()
    TextButton(onClick, Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = bottomPadding).heightIn(min = 48.dp)) {
        Icon(Icons.Rounded.FormatListNumbered, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.reader_rechapter))
    }
}

@Composable
private fun ContentsTree(
    items: List<TocItem>,
    currentHref: String?,
    fraction: Float?,
    stored: Set<String>?,
    onExpandedChange: (Set<String>) -> Unit,
    compact: Boolean,
    bottomPadding: Dp,
    onSelect: (TocItem) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyText(R.string.reader_toc_empty)
        return
    }
    // The chapter does not change while the panel is open: choosing an entry closes it.
    val currentKey = remember(items) { TocTree.currentKey(items, currentHref, fraction) }
    val expandable = remember(items) { TocTree.expandableKeys(items) }
    // The current chapter's volume always opens, even if it was collapsed last time.
    var open by remember {
        mutableStateOf(
            (stored ?: TocTree.initialExpanded(items, currentKey)) + currentKey?.let(TocTree::ancestors).orEmpty(),
        )
    }
    LaunchedEffect(Unit) { onExpandedChange(open) }
    val setOpen = { next: Set<String> ->
        open = next
        onExpandedChange(next)
    }
    val rows = remember(items, open) { TocTree.visibleRows(items, open) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme

    suspend fun centerOnCurrent(shown: List<TocTree.Row>) {
        val index = shown.indexOfFirst { it.key == currentKey }.takeIf { it >= 0 } ?: return
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == shown.size }
        listState.centerOn(index)
    }
    LaunchedEffect(Unit) { centerOnCurrent(rows) }

    Column(Modifier.fillMaxSize()) {
        if (expandable.isNotEmpty() || currentKey != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (expandable.isNotEmpty()) {
                    val allOpen = open.containsAll(expandable)
                    TextButton(onClick = { setOpen(if (allOpen) emptySet() else expandable) }) {
                        Icon(if (allOpen) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (allOpen) R.string.reader_toc_collapse_all else R.string.reader_toc_expand_all))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (currentKey != null) {
                    IconButton(
                        onClick = {
                            val next = open + TocTree.ancestors(currentKey)
                            setOpen(next)
                            scope.launch { centerOnCurrent(TocTree.visibleRows(items, next)) }
                        },
                    ) {
                        Icon(Icons.Rounded.MyLocation, contentDescription = stringResource(R.string.reader_toc_locate))
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = bottomPadding + 8.dp),
            ) {
                items(rows, key = { it.key }) { row ->
                    TocRow(
                        row = row,
                        current = row.key == currentKey,
                        chevronSlot = expandable.isNotEmpty(),
                        compact = compact,
                        onSelect = { onSelect(row.item) },
                        onToggle = { setOpen(if (row.expanded) open - row.key else open + row.key) },
                        modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultEffectsSpec(), motion.fastEffectsSpec()),
                    )
                }
            }
            FastScroller(listState, bottomPadding) { index -> rows.getOrNull(index)?.item?.label.orEmpty() }
        }
    }
}

/** Scrolls so item [index] sits in the middle of the list (or as close as the ends allow). */
private suspend fun LazyListState.centerOn(index: Int) {
    scrollToItem(index)
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val viewport = info.viewportEndOffset - info.viewportStartOffset
    scrollBy(-(viewport / 2f - item.size / 2f))
}

@Composable
private fun TocRow(
    row: TocTree.Row,
    current: Boolean,
    chevronSlot: Boolean,
    compact: Boolean,
    onSelect: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val currentLabel = stringResource(R.string.reader_toc_current)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 40.dp else 48.dp)
            // Opaque, so rows moving aside for an opening volume cover its chapters until they pass.
            .background(if (current) colors.secondaryContainer else colors.surfaceContainerLow)
            .drawBehind {
                if (!current) return@drawBehind
                val bar = 3.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - bar else 0f
                drawRect(accent, topLeft = Offset(x, 0f), size = Size(bar, size.height))
            }
            .clickable(onClick = onSelect)
            .semantics { if (current) stateDescription = currentLabel }
            .padding(start = 8.dp + (16 * row.depth).coerceAtMost(64).dp, end = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chevronSlot) {
            if (row.expandable) {
                val description = stringResource(
                    if (row.expanded) R.string.reader_toc_collapse else R.string.reader_toc_expand,
                    row.item.label,
                )
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggle)
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center,
                ) {
                    // Points along the line when closed and turns to point down when open.
                    val open = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
                    val turn by animateFloatAsState(
                        if (row.expanded) open else 0f,
                        MaterialTheme.motionScheme.defaultEffectsSpec(),
                        label = "chevron",
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.graphicsLayer { rotationZ = turn },
                    )
                }
            } else {
                Spacer(Modifier.width(40.dp))
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Text(
            text = row.item.label,
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = if (current) colors.onSecondaryContainer else colors.onSurface,
            fontWeight = when {
                current -> FontWeight.SemiBold
                row.depth == 0 -> FontWeight.Medium
                else -> FontWeight.Normal
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = if (compact) 6.dp else 10.dp),
        )
        Text(
            "${(row.item.startPercentage * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/**
 * A draggable thumb along the end edge for contents more than two screens long, with the entry
 * under it shown while dragging: a thousand-chapter novel is otherwise a long scroll.
 */
@Composable
private fun BoxScope.FastScroller(state: LazyListState, bottomPadding: Dp, labelAt: (Int) -> String) {
    val total by remember { derivedStateOf { state.layoutInfo.totalItemsCount } }
    val shown by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.size } }
    if (shown == 0 || total <= shown * 2) return
    val position by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val last = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(1)
            (state.firstVisibleItemIndex.toFloat() / last).coerceIn(0f, 1f)
        }
    }
    var track by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf<Int?>(null) }
    val density = LocalDensity.current
    val thumb = with(density) { 48.dp.toPx() }
    val thumbY = position * (track - thumb).coerceAtLeast(0f)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val jump = { y: Float ->
        val f = ((y - thumb / 2) / (track - thumb).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val index = (f * (total - shown).coerceAtLeast(0)).roundToInt()
        if (index != dragging) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        dragging = index
        scope.launch { state.scrollToItem(index) }
        Unit
    }
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .fillMaxHeight()
            .padding(bottom = bottomPadding)
            .width(28.dp)
            .onSizeChanged { track = it.height }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { jump(it.y) },
                    onDragEnd = { dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ ->
                    change.consume()
                    jump(change.position.y)
                }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, thumbY.roundToInt()) }
                .size(width = 6.dp, height = 48.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    if (dragging != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                ),
        )
    }
    dragging?.let { index ->
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-36.dp.roundToPx(), (thumbY + thumb / 2 - 24.dp.toPx()).roundToInt().coerceAtLeast(0)) }
                .widthIn(max = 240.dp)
                .heightIn(min = 48.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            shadowElevation = 2.dp,
        ) {
            Box(contentAlignment = Alignment.CenterStart) {
                Text(
                    labelAt(index),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun AnnotationList(list: List<Annotation>, empty: Int, bottomPadding: Dp, onOpen: (Annotation) -> Unit) {
    if (list.isEmpty()) {
        EmptyText(empty)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 8.dp)) {
        items(list, key = { it.id }) { annotation ->
            ListItem(
                modifier = Modifier.clickable { onOpen(annotation) },
                overlineContent = {
                    Text(
                        listOf(annotation.chapter, "${(annotation.position * 100).roundToInt()}%")
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = annotation.note?.takeIf { it.isNotBlank() }?.let { note ->
                    { Text(note, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                },
                leadingContent = if (annotation.type == AnnotationType.BOOKMARK) {
                    null
                } else {
                    {
                        Box(
                            Modifier
                                .width(4.dp)
                                .height(40.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(hexColor(annotation.color)),
                        )
                    }
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Text(annotation.text.trim(), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun EmptyText(text: Int) {
    Column(Modifier.fillMaxWidth().padding(32.dp)) {
        Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
