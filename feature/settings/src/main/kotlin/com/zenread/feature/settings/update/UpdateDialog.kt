package com.zenread.feature.settings.update

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.feature.settings.R
import com.zenread.feature.settings.about.openInBrowser

/**
 * Checks for a new release once a day when the app starts and offers it in a dialog.
 * Place once at the root of the app.
 */
@Composable
fun AutoUpdateCheck(viewModel: UpdateViewModel = hiltViewModel()) {
    LaunchedEffect(viewModel) { viewModel.autoCheckIfDue() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    state.offer?.let { release ->
        UpdateDialog(release, viewModel.currentVersion, onDismiss = viewModel::dismissOffer)
    }
}

/**
 * Offers [release]. "Download" opens its APK link in the browser, which downloads it; installing
 * over the current version keeps all data since every release is signed with the same key.
 */
@Composable
internal fun UpdateDialog(release: AppRelease, currentVersion: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_available_title, release.version)) },
        text = {
            Column {
                val size = release.size.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }
                Text(
                    if (size != null) {
                        stringResource(R.string.update_available_summary_size, currentVersion, size)
                    } else {
                        stringResource(R.string.update_available_summary, currentVersion)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (release.notes.isNotBlank()) {
                    Text(
                        release.notes,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    openInBrowser(context, release.downloadUrl)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.update_download)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_later)) }
        },
    )
}
