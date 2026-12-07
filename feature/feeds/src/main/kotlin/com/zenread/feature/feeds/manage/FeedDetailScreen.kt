// Feed settings (rename, folders as multi-select switches, unsubscribe with confirmation) informed by
// Capy Reader's EditFeedView and RemoveFeedDialog (https://github.com/jocmp/capyreader, GPL-3.0,
// 7639ad30: app/src/main/java/com/capyreader/app/ui/articles/feeds/edit/EditFeedView.kt,
// app/src/main/java/com/capyreader/app/ui/articles/RemoveFeedDialog.kt); written anew in Material 3.
package com.zenread.feature.feeds.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.add.FolderNameDialog
import com.zenread.feature.feeds.list.FeedIcon
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeedDetailScreen(
    feedId: Long,
    onBack: () -> Unit,
    viewModel: FeedDetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(feedId) { viewModel.bind(feedId) }
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var newFolder by rememberSaveable { mutableStateOf(false) }
    var confirmUnsubscribe by rememberSaveable { mutableStateOf(false) }
    val feed = detail?.feed

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(feed?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.feeds_back)) }
                },
            )
        },
    ) { padding ->
        val current = detail
        if (current == null || feed == null) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "header") { Header(feed) }
            if (feed.errorCount > 0) {
                item(key = "error") { ErrorCard(feed) }
            }
            item(key = "name") {
                Group(stringResource(R.string.feeds_detail_name)) {
                    ListItem(
                        headlineContent = { Text(feed.title) },
                        trailingContent = {
                            IconButton(onClick = { renaming = true }) { Icon(Icons.Rounded.Edit, stringResource(R.string.feeds_detail_rename)) }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            item(key = "folders") {
                Group(stringResource(R.string.feeds_detail_folders)) {
                    FlowRow(
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        current.folders.forEach { folder ->
                            val selected = folder.id in current.folderIds
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.toggleFolder(folder.id) },
                                label = { Text(folder.name) },
                                leadingIcon = if (selected) {
                                    { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                                } else {
                                    null
                                },
                            )
                        }
                        AssistChip(
                            onClick = { newFolder = true },
                            label = { Text(stringResource(R.string.feeds_folder_new)) },
                            leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(FilterChipDefaults.IconSize)) },
                        )
                    }
                    Hint(stringResource(R.string.feeds_detail_folders_hint))
                }
            }
            item(key = "fulltext") {
                Group(stringResource(R.string.feeds_detail_content)) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.feeds_detail_full_text)) },
                        supportingContent = { Text(stringResource(R.string.feeds_detail_full_text_summary)) },
                        trailingContent = { Switch(checked = feed.fullText, onCheckedChange = viewModel::setFullText) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    if (feed.suggestFullText && !feed.fullText) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                Modifier.padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.Lightbulb, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                                Text(
                                    stringResource(R.string.feeds_detail_suggest_full_text),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                FilledTonalButton(onClick = { viewModel.setFullText(true) }) { Text(stringResource(R.string.feeds_detail_turn_on)) }
                            }
                        }
                    }
                }
            }
            item(key = "unsubscribe") {
                OutlinedButton(onClick = { confirmUnsubscribe = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.feeds_detail_unsubscribe), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (renaming && feed != null) {
        RenameDialog(
            initial = feed.title,
            onConfirm = { viewModel.rename(it); renaming = false },
            onDismiss = { renaming = false },
        )
    }
    if (newFolder) {
        FolderNameDialog(
            title = stringResource(R.string.feeds_folder_new),
            initial = "",
            onConfirm = { viewModel.createFolder(it); newFolder = false },
            onDismiss = { newFolder = false },
        )
    }
    if (confirmUnsubscribe && feed != null) {
        AlertDialog(
            onDismissRequest = { confirmUnsubscribe = false },
            title = { Text(stringResource(R.string.feeds_detail_unsubscribe_title, feed.title)) },
            text = { Text(stringResource(R.string.feeds_detail_unsubscribe_body)) },
            confirmButton = {
                TextButton(onClick = { confirmUnsubscribe = false; viewModel.unsubscribe(onBack) }) {
                    Text(stringResource(R.string.feeds_detail_unsubscribe), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmUnsubscribe = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun Header(feed: FeedEntity) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        FeedIcon(feed.iconUrl, feed.title, size = 48)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(feed.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            SelectionContainer {
                Text(feed.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            feed.lastFetchedAt?.let { at ->
                Text(
                    stringResource(R.string.feeds_detail_last_fetched, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(feed: FeedEntity) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    pluralStringResource(R.plurals.feeds_detail_error_count, feed.errorCount, feed.errorCount),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                feed.lastError?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
private fun RenameDialog(initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feeds_detail_rename)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.feeds_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
internal fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    )
}
