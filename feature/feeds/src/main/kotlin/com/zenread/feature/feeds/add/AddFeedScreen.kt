// Flow (one box for site / feed / route → discovered candidates with title and latest article → pick
// folders → subscribe) informed by Capy Reader's AddFeedView (https://github.com/jocmp/capyreader,
// GPL-3.0, 7639ad30: app/src/main/java/com/capyreader/app/ui/articles/AddFeedView.kt) and Twine's
// discovery screen; written anew in Material 3.
package com.zenread.feature.feeds.add

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.data.feeds.discovery.DiscoverySource
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.fetch.FetchResult
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.list.FeedIcon

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddFeedScreen(
    onBack: () -> Unit,
    onDone: (feedId: Long) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: AddFeedViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val selectedFolders by viewModel.selectedFolders.collectAsStateWithLifecycle()
    val subscribed by viewModel.subscribedUrls.collectAsStateWithLifecycle()
    val subscribing by viewModel.subscribing.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var newFolder by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(viewModel) { viewModel.subscribed.collect { done(it) } }
    val find = {
        keyboard?.hide()
        viewModel.find(input)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.feeds_add_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.feeds_back)) }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "input") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text(stringResource(R.string.feeds_add_input_label)) },
                        placeholder = { Text("https://example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { find() }),
                        trailingIcon = {
                            IconButton(onClick = find, enabled = input.isNotBlank()) {
                                Icon(Icons.Rounded.Search, stringResource(R.string.feeds_add_find))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.feeds_add_input_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            when (val current = state) {
                AddFeedState.Idle -> Unit
                AddFeedState.Searching -> item(key = "searching") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { LoadingIndicator() }
                }
                AddFeedState.NotFound -> item(key = "message") { Message(stringResource(R.string.feeds_add_not_found)) }
                AddFeedState.NeedsRssHubInstance -> item(key = "message") {
                    Message(stringResource(R.string.feeds_add_needs_rsshub)) {
                        FilledTonalButton(onClick = onOpenSettings) { Text(stringResource(R.string.feeds_add_open_settings)) }
                    }
                }
                is AddFeedState.Failed -> item(key = "message") { Message(failureText(current)) }
                is AddFeedState.Found -> {
                    item(key = "folders") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.feeds_add_folders),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                folders.forEach { folder ->
                                    val selected = folder.id in selectedFolders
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
                        }
                    }
                    items(current.candidates, key = { it.url }) { candidate ->
                        CandidateCard(
                            candidate = candidate,
                            alreadySubscribed = candidate.url in subscribed,
                            enabled = !subscribing,
                            onSubscribe = { viewModel.subscribe(candidate) },
                        )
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
}

@Composable
private fun CandidateCard(candidate: FeedCandidate, alreadySubscribed: Boolean, enabled: Boolean, onSubscribe: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FeedIcon(candidate.iconUrl ?: candidate.feed.iconUrl, candidate.title, size = 40)
                Column(Modifier.weight(1f)) {
                    Text(candidate.title.ifBlank { candidate.url }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        candidate.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            candidate.latestItemTitle?.takeIf { it.isNotBlank() }?.let { latest ->
                Text(
                    stringResource(R.string.feeds_add_latest, latest),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(sourceLabel(candidate.source)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (alreadySubscribed) {
                    TextButton(onClick = {}, enabled = false) { Text(stringResource(R.string.feeds_add_already)) }
                } else {
                    Button(onClick = onSubscribe, enabled = enabled) { Text(stringResource(R.string.feeds_add_subscribe)) }
                }
            }
        }
    }
}

private fun sourceLabel(source: DiscoverySource): Int = when (source) {
    DiscoverySource.DIRECT -> R.string.feeds_add_source_direct
    DiscoverySource.LINK_ALTERNATE -> R.string.feeds_add_source_link
    DiscoverySource.KNOWN_SITE -> R.string.feeds_add_source_known
    DiscoverySource.GUESS -> R.string.feeds_add_source_guess
}

@Composable
private fun failureText(failed: AddFeedState.Failed): String = when (failed.reason) {
    FetchResult.Reason.INVALID_URL -> stringResource(R.string.feeds_add_invalid)
    FetchResult.Reason.NETWORK -> stringResource(R.string.feeds_add_network)
    FetchResult.Reason.HTTP -> stringResource(R.string.feeds_add_http, failed.httpCode ?: 0)
    FetchResult.Reason.NOT_A_FEED, FetchResult.Reason.TOO_LARGE -> stringResource(R.string.feeds_add_not_found)
}

@Composable
private fun Message(text: String, action: (@Composable () -> Unit)? = null) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            action?.invoke()
        }
    }
}

/** Name a new folder or rename one. */
@Composable
internal fun FolderNameDialog(title: String, initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                modifier = Modifier.focusRequester(focus),
                value = name,
                onValueChange = { name = it.take(60) },
                label = { Text(stringResource(R.string.feeds_folder_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onConfirm(name.trim()) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.feeds_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
