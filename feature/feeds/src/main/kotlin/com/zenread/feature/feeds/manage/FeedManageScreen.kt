// Grouping feeds by folder with unread counts and per-folder actions (rename, delete) follows Capy
// Reader's feed list (https://github.com/jocmp/capyreader, GPL-3.0, 7639ad30:
// app/src/main/java/com/capyreader/app/ui/articles/{FolderActionMenuItems,RemoveFolderDialog}.kt);
// written anew in Material 3.
package com.zenread.feature.feeds.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.add.FolderNameDialog
import com.zenread.feature.feeds.list.FeedIcon
import com.zenread.feature.feeds.opml.rememberOpmlActions

/** Subscriptions grouped by folder, with unread counts and failing feeds marked (docs/feeds.md §9). */
@Composable
fun FeedManageScreen(
    onBack: () -> Unit,
    onOpenFeed: (Long) -> Unit,
    onAddFeed: () -> Unit,
    viewModel: FeedManageViewModel = hiltViewModel(),
) {
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val opml = rememberOpmlActions()
    var newFolder by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FeedFolderEntity?>(null) }
    var deleting by remember { mutableStateOf<FeedFolderEntity?>(null) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.feeds_manage)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.feeds_back)) }
                },
                actions = {
                    IconButton(onClick = onAddFeed) { Icon(Icons.Rounded.Add, stringResource(R.string.feeds_add)) }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.feeds_more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feeds_folder_new)) },
                                leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null) },
                                onClick = { menu = false; newFolder = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feeds_import_opml)) },
                                leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                                onClick = { menu = false; opml.import() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feeds_export_opml)) },
                                leadingIcon = { Icon(Icons.Rounded.FileUpload, null) },
                                onClick = { menu = false; opml.export() },
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val list = groups
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            list.isEmpty() -> EmptyState(
                icon = Icons.Rounded.RssFeed,
                title = stringResource(R.string.feeds_empty_title),
                body = stringResource(R.string.feeds_empty_body),
                modifier = Modifier.padding(padding),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val folderCount = list.count { it.folder != null }
                list.forEachIndexed { groupIndex, group ->
                    val folder = group.folder
                    item(key = "folder-${folder?.id ?: "none"}", contentType = "header") {
                        FolderHeader(
                            name = folder?.name ?: stringResource(R.string.feeds_folder_none),
                            count = group.feeds.size,
                            unread = group.unreadCount,
                            actions = folder?.let {
                                {
                                    FolderMenu(
                                        canMoveUp = groupIndex > 0,
                                        canMoveDown = groupIndex < folderCount - 1,
                                        onRename = { renaming = folder },
                                        onDelete = { deleting = folder },
                                        onMoveUp = { viewModel.moveFolder(folder.id, -1) },
                                        onMoveDown = { viewModel.moveFolder(folder.id, 1) },
                                    )
                                }
                            },
                        )
                    }
                    if (group.feeds.isEmpty()) {
                        item(key = "empty-${folder?.id}", contentType = "empty") {
                            Text(
                                stringResource(R.string.feeds_folder_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    group.feeds.forEachIndexed { index, summary ->
                        item(key = "feed-${folder?.id ?: "none"}-${summary.feed.id}", contentType = "feed") {
                            FeedRow(
                                summary = summary,
                                shape = segmentShape(index, group.feeds.size),
                                onClick = { onOpenFeed(summary.feed.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (newFolder) {
        FolderNameDialog(
            title = stringResource(R.string.feeds_folder_new),
            initial = "",
            onConfirm = { viewModel.createFolder(it); newFolder = false },
            onDismiss = { newFolder = false },
        )
    }
    renaming?.let { folder ->
        FolderNameDialog(
            title = stringResource(R.string.feeds_folder_rename),
            initial = folder.name,
            onConfirm = { viewModel.renameFolder(folder.id, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { folder ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.feeds_folder_delete_title, folder.name)) },
            text = { Text(stringResource(R.string.feeds_folder_delete_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteFolder(folder.id); deleting = null }) {
                    Text(stringResource(R.string.feeds_folder_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun FolderHeader(name: String, count: Int, unread: Int, actions: (@Composable () -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.feeds_folder_summary, count, unread),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        actions?.invoke()
    }
}

@Composable
private fun FolderMenu(
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.feeds_folder_actions)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feeds_folder_rename)) },
                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                onClick = { open = false; onRename() },
            )
            if (canMoveUp) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feeds_folder_move_up)) },
                    leadingIcon = { Icon(Icons.Rounded.ArrowUpward, null) },
                    onClick = { open = false; onMoveUp() },
                )
            }
            if (canMoveDown) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feeds_folder_move_down)) },
                    leadingIcon = { Icon(Icons.Rounded.ArrowDownward, null) },
                    onClick = { open = false; onMoveDown() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feeds_folder_delete)) },
                leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                onClick = { open = false; onDelete() },
            )
        }
    }
}

@Composable
private fun FeedRow(summary: FeedSummary, shape: RoundedCornerShape, onClick: () -> Unit) {
    val feed = summary.feed
    Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            leadingContent = { FeedIcon(feed.iconUrl, feed.title, size = 32) },
            supportingContent = if (summary.hasError) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 2.dp))
                        Text(
                            feed.lastError ?: stringResource(R.string.feeds_feed_error),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                null
            },
            trailingContent = if (summary.unreadCount > 0) {
                { Badge(containerColor = MaterialTheme.colorScheme.secondaryContainer) { Text(summary.unreadCount.toString()) } }
            } else {
                null
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            headlineContent = { Text(feed.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    }
}

/** Expressive grouped-list shape, as in Settings: large outer corners, small inner ones. */
internal fun segmentShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 24.dp
    val inner = 4.dp
    return RoundedCornerShape(
        topStart = if (index == 0) outer else inner,
        topEnd = if (index == 0) outer else inner,
        bottomStart = if (index == count - 1) outer else inner,
        bottomEnd = if (index == count - 1) outer else inner,
    )
}
