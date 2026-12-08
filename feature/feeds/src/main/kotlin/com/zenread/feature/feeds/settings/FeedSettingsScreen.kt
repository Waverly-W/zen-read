package com.zenread.feature.feeds.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.rsshub.RssHub
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.data.FeedsGateway
import com.zenread.feature.feeds.manage.Group
import com.zenread.feature.feeds.manage.Hint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class FeedSettingsViewModel @Inject constructor(
    private val gateway: FeedsGateway,
) : ViewModel() {
    val settings: StateFlow<FeedSettings?> = gateway.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val moved = Channel<Int>(Channel.BUFFERED)

    /** How many subscriptions moved after the RSSHub instance changed. */
    val movedFeeds: Flow<Int> = moved.receiveAsFlow()

    fun setInterval(hours: Int) = launch { gateway.setRefreshIntervalHours(hours) }
    fun setWifiOnly(enabled: Boolean) = launch { gateway.setWifiOnly(enabled) }
    fun setSeenDays(days: Int) = launch { gateway.setSeenRetentionDays(days) }
    fun setUnseenDays(days: Int) = launch { gateway.setUnseenRetentionDays(days) }
    fun setMaxItems(count: Int) = launch { gateway.setMaxItemsPerFeed(count) }

    fun setRssHubInstance(url: String) = launch {
        val count = gateway.setRssHubInstance(url)
        moved.send(count)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        val SEEN_DAYS = listOf(7, 30, 90, 365)
        val UNSEEN_DAYS = listOf(30, 90, 180, 365)
        val MAX_ITEMS = listOf(100, 200, 500, 1000)
    }
}

/** Settings › Feeds (docs/feeds.md §9): refresh, cleanup, RSSHub. */
@Composable
fun FeedSettingsScreen(
    onBack: () -> Unit,
    viewModel: FeedSettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.movedFeeds.collect { count ->
            snackbar.showSnackbar(
                if (count > 0) {
                    resources.getQuantityString(R.plurals.feeds_settings_rsshub_moved, count, count)
                } else {
                    resources.getString(R.string.feeds_settings_rsshub_saved)
                },
            )
        }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.feeds_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.feeds_back)) }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val current = settings ?: return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "refresh") {
                Group(stringResource(R.string.feeds_settings_section_refresh)) {
                    Text(
                        stringResource(R.string.feeds_settings_interval),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        FeedSettings.REFRESH_INTERVALS.forEachIndexed { index, hours ->
                            SegmentedButton(
                                selected = current.refreshIntervalHours == hours,
                                onClick = { viewModel.setInterval(hours) },
                                shape = SegmentedButtonDefaults.itemShape(index, FeedSettings.REFRESH_INTERVALS.size),
                            ) { Text(stringResource(R.string.feeds_settings_hours, hours)) }
                        }
                    }
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.feeds_settings_wifi_only)) },
                        supportingContent = { Text(stringResource(R.string.feeds_settings_wifi_only_summary)) },
                        trailingContent = { Switch(checked = current.wifiOnly, onCheckedChange = viewModel::setWifiOnly) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            item(key = "cleanup") {
                Group(stringResource(R.string.feeds_settings_section_cleanup)) {
                    ChoiceRow(
                        title = stringResource(R.string.feeds_settings_seen_days),
                        value = current.seenRetentionDays,
                        options = FeedSettingsViewModel.SEEN_DAYS,
                        label = { pluralStringResource(R.plurals.feeds_settings_days, it, it) },
                        onChoose = viewModel::setSeenDays,
                    )
                    ChoiceRow(
                        title = stringResource(R.string.feeds_settings_unseen_days),
                        value = current.unseenRetentionDays,
                        options = FeedSettingsViewModel.UNSEEN_DAYS,
                        label = { pluralStringResource(R.plurals.feeds_settings_days, it, it) },
                        onChoose = viewModel::setUnseenDays,
                    )
                    ChoiceRow(
                        title = stringResource(R.string.feeds_settings_max_items),
                        value = current.maxItemsPerFeed,
                        options = FeedSettingsViewModel.MAX_ITEMS,
                        label = { pluralStringResource(R.plurals.feeds_settings_items, it, it) },
                        onChoose = viewModel::setMaxItems,
                    )
                    Hint(stringResource(R.string.feeds_settings_cleanup_hint))
                }
            }
            item(key = "rsshub") {
                Group(stringResource(R.string.feeds_settings_section_rsshub)) {
                    RssHubRow(current.rssHubInstance, onSave = viewModel::setRssHubInstance)
                    Hint(stringResource(R.string.feeds_settings_rsshub_hint))
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, value: Int, options: List<Int>, label: @Composable (Int) -> String, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        trailingContent = {
            Box {
                TextButton(onClick = { open = true }) {
                    Text(label(value))
                    Icon(Icons.Rounded.ArrowDropDown, null)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    (options + value).distinct().sorted().forEach { option ->
                        DropdownMenuItem(text = { Text(label(option)) }, onClick = { open = false; onChoose(option) })
                    }
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun RssHubRow(instance: String, onSave: (String) -> Unit) {
    var text by rememberSaveable(instance) { mutableStateOf(instance) }
    var confirm by remember { mutableStateOf(false) }
    val normalized = RssHub.normalizeInstance(text).orEmpty()
    val valid = text.isBlank() || normalized.isNotEmpty()
    val changed = normalized != instance
    val save = {
        // Moving existing subscriptions is worth a confirmation; a first setup or clearing is not.
        if (instance.isNotEmpty() && normalized.isNotEmpty()) confirm = true else onSave(text)
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.feeds_settings_rsshub)) },
            placeholder = { Text("https://rsshub.example.com") },
            singleLine = true,
            isError = !valid,
            supportingText = if (!valid) {
                { Text(stringResource(R.string.feeds_settings_rsshub_invalid)) }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid && changed) save() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = save, enabled = valid && changed) { Text(stringResource(R.string.feeds_settings_rsshub_save)) }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.feeds_settings_rsshub_confirm_title)) },
            text = { Text(stringResource(R.string.feeds_settings_rsshub_confirm_body, instance, normalized)) },
            confirmButton = { TextButton(onClick = { confirm = false; onSave(text) }) { Text(stringResource(R.string.feeds_settings_rsshub_save)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
