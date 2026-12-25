package com.zenread.feature.feeds.list

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.component.OnTabReselected
import com.zenread.core.designsystem.component.SearchableTopBar
import com.zenread.core.designsystem.component.floatingBottomPadding
import com.zenread.core.designsystem.component.returnToTop
import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.repo.ReadFilter
import com.zenread.data.feeds.save.SaveFailure
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.opml.rememberOpmlActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The 「订阅」 tab (docs/feeds.md §9): unread / read, folder and feed chips, swipe to sort, pull to
 * refresh. Tapping an item opens its saved book or a preview.
 */
@Composable
fun FeedsScreen(
    onOpenBook: (bookId: Long) -> Unit,
    onOpenPreview: (ArticlePreview) -> Unit,
    /** A feed item that was saved to the shelf: its book, read with 「上一篇 / 下一篇」. */
    onOpenItemBook: (bookId: Long, feedItemId: Long) -> Unit,
    onAddFeed: () -> Unit,
    /** [failingOnly]: open on the 「失败」 filter. */
    onManageFeeds: (failingOnly: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: FeedsViewModel = hiltViewModel(),
) {
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val activity by viewModel.activity.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val fetchingItemId by viewModel.fetchingItemId.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    var unsubscribing by remember { mutableStateOf<FeedItemRow?>(null) }
    val focusManager = LocalFocusManager.current
    val closeSearch = {
        // The search field stays on screen while it fades out; without this so would the keyboard.
        focusManager.clearFocus()
        searching = false
        viewModel.setQuery("")
    }
    BackHandler(enabled = searching) { closeSearch() }
    val opml = rememberOpmlActions()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val listState = rememberLazyListState()
    val openBook by rememberUpdatedState(onOpenBook)
    val openPreview by rememberUpdatedState(onOpenPreview)
    val openItemBook by rememberUpdatedState(onOpenItemBook)

    // "now" for relative times, ticking once a minute.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    LaunchedEffect(Unit) { viewModel.onShown() }
    // What arrives while the list is on screen is not new: the tab's dot is for what comes later.
    DisposableEffect(viewModel) {
        viewModel.onListSeen()
        onDispose { viewModel.onListSeen() }
    }

    LaunchedEffect(viewModel) {
        viewModel.eventFlow.collect { event ->
            when (event) {
                is FeedsEvent.Open -> when (val target = event.target) {
                    is OpenTarget.Book -> openItemBook(target.bookId, event.itemId)
                    is OpenTarget.Preview -> openPreview(target.preview)
                    OpenTarget.Unavailable -> scope.launch { snackbar.showSnackbar(resources.getString(R.string.feeds_open_unavailable)) }
                }
                is FeedsEvent.Saved -> scope.launch {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(if (event.alreadyExisted) R.string.feeds_saved_already else R.string.feeds_saved),
                        actionLabel = resources.getString(R.string.feeds_open),
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) openBook(event.bookId)
                }
                is FeedsEvent.SaveFailed -> scope.launch {
                    snackbar.showSnackbar(resources.getString(saveFailureMessage(event.reason)))
                }
                is FeedsEvent.MarkedRead -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.feeds_marked_read),
                        actionLabel = resources.getString(R.string.feeds_undo),
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoMarkRead(event.itemId)
                }
                is FeedsEvent.MarkedMany -> scope.launch {
                    snackbar.showSnackbar(resources.getQuantityString(R.plurals.feeds_marked_many, event.count, event.count))
                }
                is FeedsEvent.Refreshed -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(refreshedMessage(resources, event))
                }
                is FeedsEvent.Unsubscribed -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(resources.getString(R.string.feeds_unsubscribed, event.feedTitle))
                }
            }
        }
    }

    // Paging: load the next page when the end comes into view.
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LOAD_MORE_AHEAD
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) viewModel.loadMore() }
    }
    // Back to the top when the filter changes, but not when the list comes back into view: after
    // an article or another tab it is still where the reader left it.
    val shownFilter = remember { arrayOf(filter) }
    LaunchedEffect(filter) {
        if (shownFilter[0] == filter) return@LaunchedEffect
        shownFilter[0] = filter
        listState.scrollToItem(0)
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    OnTabReselected { listState.returnToTop(scrollBehavior) }
    val current = overview
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            val barColor = MaterialTheme.colorScheme.surface
            Column(Modifier.background(barColor)) {
                SearchableTopBar(
                    searching = searching,
                    searchBar = { FeedsSearchBar(query = query, onQueryChange = viewModel::setQuery, onClose = closeSearch) },
                ) {
                    Column {
                        LargeFlexibleTopAppBar(
                            title = { Text(stringResource(R.string.feeds_title)) },
                            actions = {
                                if (current?.hasFeeds == true) {
                                    IconButton(onClick = { searching = true }) {
                                        Icon(Icons.Rounded.Search, stringResource(R.string.feeds_search))
                                    }
                                    if (filter.read == ReadFilter.UNREAD) {
                                        IconButton(onClick = { confirmAll = true }) {
                                            Icon(Icons.Rounded.DoneAll, stringResource(R.string.feeds_mark_all_read))
                                        }
                                    }
                                }
                                IconButton(onClick = onAddFeed) { Icon(Icons.Rounded.Add, stringResource(R.string.feeds_add)) }
                                FeedsMenu(
                                    hasFeeds = current?.hasFeeds == true,
                                    onManage = { onManageFeeds(false) },
                                    onImport = opml.import,
                                    onExport = opml.export,
                                    onSettings = onOpenSettings,
                                )
                            },
                            scrollBehavior = scrollBehavior,
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor, scrolledContainerColor = barColor),
                        )
                        if (current?.hasFeeds == true) {
                            FeedsFilterBar(
                                overview = current,
                                filter = filter,
                                onRead = viewModel::setRead,
                                onFolder = viewModel::selectFolder,
                                onFeed = viewModel::selectFeed,
                            )
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val results = searchResults
        when {
            current == null -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            !current.hasFeeds -> EmptyState(
                icon = Icons.Rounded.RssFeed,
                title = stringResource(R.string.feeds_empty_title),
                body = stringResource(R.string.feeds_empty_body),
                modifier = Modifier.padding(padding),
                action = {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onAddFeed) { Text(stringResource(R.string.feeds_add)) }
                        OutlinedButton(onClick = opml.import) { Text(stringResource(R.string.feeds_import_opml)) }
                    }
                },
            )
            searching && results != null -> ItemList(
                items = results,
                state = rememberLazyListState(),
                padding = padding,
                now = now,
                fetchingItemId = fetchingItemId,
                header = null,
                onOpen = viewModel::open,
                onToggleRead = viewModel::toggleRead,
                onSave = viewModel::saveToShelf,
                onMarkAbove = null,
                onUnsubscribe = { unsubscribing = it },
                empty = {
                    EmptyState(
                        icon = Icons.Rounded.SearchOff,
                        title = stringResource(R.string.feeds_search_empty),
                        body = stringResource(R.string.feeds_search_empty_body),
                    )
                },
            )
            // Pulling starts a refresh but nothing spins: the indicator springs back at once and
            // the progress pill shows how far the refresh is (docs/feeds.md §9).
            else -> PullToRefreshBox(
                isRefreshing = false,
                onRefresh = viewModel::refresh,
                modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            ) {
                val list = items.items
                if (list == null) {
                    Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingIndicator() }
                } else {
                    ItemList(
                        items = list,
                        state = listState,
                        padding = PaddingValues(bottom = padding.calculateBottomPadding()),
                        now = now,
                        fetchingItemId = fetchingItemId,
                        header = if (current.failing.isNotEmpty()) {
                            { FailingFeedsBanner(count = current.failing.size, onClick = { onManageFeeds(true) }) }
                        } else {
                            null
                        },
                        onOpen = viewModel::open,
                        onToggleRead = viewModel::toggleRead,
                        onSave = viewModel::saveToShelf,
                        onMarkAbove = if (filter.read == ReadFilter.UNREAD) viewModel::markAboveRead else null,
                        onUnsubscribe = { unsubscribing = it },
                        empty = {
                            if (filter.read == ReadFilter.UNREAD) {
                                EmptyState(
                                    icon = Icons.Rounded.TaskAlt,
                                    title = stringResource(R.string.feeds_unread_empty),
                                    body = stringResource(R.string.feeds_unread_empty_body),
                                )
                            } else {
                                EmptyState(
                                    icon = Icons.Rounded.RssFeed,
                                    title = stringResource(R.string.feeds_read_empty),
                                    body = stringResource(R.string.feeds_read_empty_body),
                                )
                            }
                        },
                    )
                }
                FeedActivityIndicator(activity, Modifier.align(Alignment.TopCenter))
            }
        }
    }

    unsubscribing?.let { item ->
        AlertDialog(
            onDismissRequest = { unsubscribing = null },
            title = { Text(stringResource(R.string.feeds_detail_unsubscribe_title, item.feedTitle)) },
            text = { Text(stringResource(R.string.feeds_detail_unsubscribe_body)) },
            confirmButton = {
                TextButton(onClick = { unsubscribing = null; viewModel.unsubscribe(item.feedId, item.feedTitle) }) {
                    Text(stringResource(R.string.feeds_detail_unsubscribe), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { unsubscribing = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(stringResource(R.string.feeds_mark_all_read_title)) },
            text = {
                Text(
                    stringResource(
                        if (filter.folderId != null || filter.feedId != null) R.string.feeds_mark_all_read_filtered else R.string.feeds_mark_all_read_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmAll = false; viewModel.markAllRead() }) { Text(stringResource(R.string.feeds_mark_all_read)) }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

private const val LOAD_MORE_AHEAD = 10

/** What pull-to-refresh found: failures first, else the number of new articles, else 「已是最新」. */
internal fun refreshedMessage(res: Resources, event: FeedsEvent.Refreshed): String = when {
    event.error -> res.getString(R.string.feeds_refresh_error)
    event.failed > 0 -> res.getQuantityString(R.plurals.feeds_refresh_failed, event.failed, event.failed)
    event.newItems > 0 -> res.getQuantityString(R.plurals.feeds_refresh_new, event.newItems, event.newItems)
    else -> res.getString(R.string.feeds_refresh_up_to_date)
}

/** Messages shared with the share screen (strings_share.xml). */
internal fun saveFailureMessage(reason: SaveFailure?): Int = when (reason) {
    SaveFailure.INVALID_URL -> R.string.share_failure_invalid_url
    SaveFailure.NETWORK -> R.string.share_failure_network
    SaveFailure.HTTP_ERROR -> R.string.feeds_save_failed
    SaveFailure.UNSUPPORTED_PAGE -> R.string.share_failure_unsupported
    SaveFailure.EXTRACTION_FAILED -> R.string.share_failure_extraction
    SaveFailure.NO_ARTICLE -> R.string.share_failure_no_article
    SaveFailure.IMPORT_FAILED -> R.string.share_failure_import
    null -> R.string.feeds_save_failed
}

@Composable
private fun ItemList(
    items: List<FeedItemRow>,
    state: LazyListState,
    padding: PaddingValues,
    now: Long,
    fetchingItemId: Long?,
    header: (@Composable () -> Unit)?,
    onOpen: (Long) -> Unit,
    onToggleRead: (FeedItemRow) -> Unit,
    onSave: (Long) -> Unit,
    onMarkAbove: ((Long) -> Unit)?,
    onUnsubscribe: (FeedItemRow) -> Unit,
    empty: @Composable () -> Unit,
) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding(),
            bottom = padding.calculateBottomPadding() + floatingBottomPadding(own = 24.dp),
        ),
    ) {
        if (header != null) item(key = "header", contentType = "header") { header() }
        if (items.isEmpty()) {
            item(key = "empty", contentType = "empty") { Box(Modifier.fillParentMaxSize()) { empty() } }
        }
        items(items, key = { it.id }, contentType = { "item" }) { item ->
            Column(Modifier.animateItem()) {
                FeedItemCard(
                    item = item,
                    now = now,
                    fetching = item.id == fetchingItemId,
                    onOpen = { onOpen(item.id) },
                    onToggleRead = { onToggleRead(item) },
                    onSave = { onSave(item.id) },
                    onMarkAbove = onMarkAbove?.let { mark -> { mark(item.id) } },
                    onUnsubscribe = { onUnsubscribe(item) },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

@Composable
private fun FailingFeedsBanner(count: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                pluralStringResource(R.plurals.feeds_failing_banner, count, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 「未读 / 已读」 plus folder chips and a feed drop-down chip. */
@Composable
private fun FeedsFilterBar(
    overview: FeedsOverview,
    filter: ItemFilter,
    onRead: (ReadFilter) -> Unit,
    onFolder: (Long?) -> Unit,
    onFeed: (Long?) -> Unit,
) {
    // Unread counts only in 「未读」, where they match what the chip shows.
    val unread: (Int) -> Int? = { count -> count.takeIf { filter.read == ReadFilter.UNREAD && it > 0 } }
    Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            ReadFilter.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = filter.read == option,
                    onClick = { onRead(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, ReadFilter.entries.size),
                ) {
                    Text(stringResource(if (option == ReadFilter.UNREAD) R.string.feeds_filter_unread else R.string.feeds_filter_read))
                }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "all") {
                val all = filter.folderId == null && filter.feedId == null
                FilterChip(
                    selected = all,
                    onClick = { if (filter.folderId != null) onFolder(filter.folderId) else if (filter.feedId != null) onFeed(filter.feedId) },
                    label = { ChipLabel(stringResource(R.string.feeds_filter_all), unread(overview.unreadTotal)) },
                )
            }
            items(overview.folders, key = { "folder-${it.id}" }) { folder ->
                val selected = filter.folderId == folder.id
                FilterChip(
                    selected = selected,
                    onClick = { onFolder(folder.id) },
                    label = { ChipLabel(folder.name, unread(overview.unreadIn(folder.id))) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            }
            if (overview.feeds.size > 1) {
                item(key = "feeds") {
                    var open by remember { mutableStateOf(false) }
                    val selected = overview.feeds.firstOrNull { it.feed.id == filter.feedId }
                    Box {
                        FilterChip(
                            selected = selected != null,
                            onClick = { open = true },
                            label = {
                                ChipLabel(
                                    selected?.feed?.title ?: stringResource(R.string.feeds_filter_feed),
                                    selected?.let { unread(it.unreadCount) },
                                )
                            },
                            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(FilterChipDefaults.IconSize)) },
                        )
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            overview.feeds.forEach { summary ->
                                DropdownMenuItem(
                                    text = { Text(summary.feed.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingIcon = { FeedIcon(summary.feed.iconUrl, summary.feed.title, size = 20) },
                                    trailingIcon = when {
                                        summary.feed.id == filter.feedId -> { { Icon(Icons.Rounded.Check, null) } }
                                        summary.unreadCount > 0 -> { { Text(summary.unreadCount.toString(), style = MaterialTheme.typography.labelMedium) } }
                                        else -> null
                                    },
                                    onClick = { open = false; onFeed(summary.feed.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A chip's name, then its unread count in a quieter tone when there is one. */
@Composable
private fun ChipLabel(text: String, unread: Int?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (unread != null) {
            val description = pluralStringResource(R.plurals.feeds_unread_count, unread, unread)
            Text(
                if (unread > MAX_SHOWN_COUNT) "$MAX_SHOWN_COUNT+" else unread.toString(),
                color = LocalContentColor.current.copy(alpha = 0.7f),
                modifier = Modifier.padding(start = 6.dp).semantics { contentDescription = description },
            )
        }
    }
}

private const val MAX_SHOWN_COUNT = 999

@Composable
private fun FeedsMenu(
    hasFeeds: Boolean,
    onManage: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onSettings: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.feeds_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (hasFeeds) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feeds_manage)) },
                    leadingIcon = { Icon(Icons.Rounded.Tune, null) },
                    onClick = { open = false; onManage() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feeds_import_opml)) },
                leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                onClick = { open = false; onImport() },
            )
            if (hasFeeds) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feeds_export_opml)) },
                    leadingIcon = { Icon(Icons.Rounded.FileUpload, null) },
                    onClick = { open = false; onExport() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feeds_settings)) },
                leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                onClick = { open = false; onSettings() },
            )
        }
    }
}

@Composable
private fun FeedsSearchBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.feeds_search_close)) }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.feeds_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange(""); focus.requestFocus() }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.feeds_search_clear))
                }
            }
        },
    )
}
