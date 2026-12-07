package com.zenread.feature.feeds.opml

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.feature.feeds.R

/** Starts OPML import / export; results show in a dialog drawn by [rememberOpmlActions]. */
@Stable
class OpmlActions(val import: () -> Unit, val export: () -> Unit)

private val OPML_TYPES = arrayOf("text/x-opml", "text/xml", "application/xml", "application/octet-stream", "text/plain", "*/*")

/** File pickers for OPML plus the progress / summary dialog. */
@Composable
fun rememberOpmlActions(viewModel: OpmlViewModel = hiltViewModel()): OpmlActions {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri != null) viewModel.export(uri)
    }
    OpmlDialog(state, onDismiss = viewModel::dismiss)
    return remember(open, create) {
        OpmlActions(
            import = { open.launch(OPML_TYPES) },
            export = { create.launch("zenread-feeds.opml") },
        )
    }
}

@Composable
private fun OpmlDialog(state: OpmlState, onDismiss: () -> Unit) {
    when (state) {
        OpmlState.Idle -> Unit
        OpmlState.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.feeds_opml_working)) },
            text = { LoadingIndicator() },
            confirmButton = {},
        )
        is OpmlState.Imported -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.feeds_opml_imported_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluralStringResource(R.plurals.feeds_opml_added, state.added, state.added))
                    if (state.alreadySubscribed > 0) {
                        Text(pluralStringResource(R.plurals.feeds_opml_existing, state.alreadySubscribed, state.alreadySubscribed))
                    }
                    if (state.failed.isNotEmpty()) {
                        Text(
                            pluralStringResource(R.plurals.feeds_opml_failed, state.failed.size, state.failed.size),
                            color = MaterialTheme.colorScheme.error,
                        )
                        LazyColumn(Modifier.heightIn(max = 200.dp)) {
                            items(state.failed) { failure ->
                                Text(
                                    "${failure.title.ifBlank { "—" }}  ${failure.url}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (state.added > 0) {
                        Text(
                            stringResource(R.string.feeds_opml_refreshing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.feeds_ok)) } },
        )
        OpmlState.Exported -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.feeds_opml_exported)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.feeds_ok)) } },
        )
        is OpmlState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    stringResource(
                        when (state.kind) {
                            OpmlState.Failed.Kind.NOT_OPML -> R.string.feeds_opml_not_opml
                            OpmlState.Failed.Kind.READ -> R.string.feeds_opml_read_failed
                            OpmlState.Failed.Kind.WRITE -> R.string.feeds_opml_write_failed
                        },
                    ),
                )
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.feeds_ok)) } },
        )
    }
}
