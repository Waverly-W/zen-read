package com.zenread.feature.library.transfer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.data.library.transfer.TransferItem
import com.zenread.data.library.transfer.TransferRules
import com.zenread.data.library.transfer.TransferStatus
import com.zenread.feature.library.R
import kotlinx.serialization.Serializable

/** Wi-Fi transfer: send books from a computer's browser on the same network. */
@Serializable
data object WifiTransferKey : NavKey

@Composable
fun WifiTransferScreen(
    onBack: () -> Unit,
    viewModel: WifiTransferViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The computer talks to this phone directly, so it must not fall asleep mid-transfer.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LifecycleStartEffect(viewModel) {
        viewModel.onForeground()
        onStopOrDispose { viewModel.onBackground() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transfer_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.transfer_back))
                    }
                },
            )
        },
    ) { padding ->
        when (state.phase) {
            TransferPhase.NO_NETWORK -> {
                val context = LocalContext.current
                EmptyState(
                    icon = Icons.Rounded.WifiOff,
                    title = stringResource(R.string.transfer_no_network_title),
                    body = stringResource(R.string.transfer_no_network_body),
                    modifier = Modifier.padding(padding),
                    action = {
                        Button(onClick = {
                            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                Settings.Panel.ACTION_WIFI
                            } else {
                                Settings.ACTION_WIFI_SETTINGS
                            }
                            try {
                                context.startActivity(Intent(action))
                            } catch (_: ActivityNotFoundException) {
                                // Some builds have no Wi-Fi panel; nothing else to offer.
                            }
                        }) { Text(stringResource(R.string.transfer_open_wifi_settings)) }
                    },
                )
            }
            TransferPhase.ERROR -> EmptyState(
                icon = Icons.Rounded.ErrorOutline,
                title = stringResource(R.string.transfer_error_title),
                body = stringResource(R.string.transfer_error_body),
                modifier = Modifier.padding(padding),
                action = { Button(onClick = viewModel::retry) { Text(stringResource(R.string.transfer_retry)) } },
            )
            TransferPhase.RUNNING -> Running(state, padding)
            TransferPhase.CHECKING, TransferPhase.STARTING, TransferPhase.PAUSED ->
                Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
        }
    }
}

@Composable
private fun Running(state: WifiTransferUiState, padding: PaddingValues) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "address") { AddressCard(url = state.url.orEmpty(), ethernet = state.ethernet) }
        item(key = "note") { Note() }
        item(key = "header") {
            Text(
                text = stringResource(R.string.transfer_received),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 4.dp, top = 12.dp),
            )
        }
        if (state.received.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.transfer_received_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        items(state.received, key = { it.key }) { ReceivedRow(it.item) }
    }
}

@Composable
private fun AddressCard(url: String, ethernet: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (ethernet) Icons.Rounded.SettingsEthernet else Icons.Rounded.Wifi,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(if (ethernet) R.string.transfer_connected_ethernet else R.string.transfer_connected_wifi),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Text(stringResource(R.string.transfer_address_label), style = MaterialTheme.typography.bodyMedium)
            // "http://" is lighter: it has to be typed, but the rest is what people read out.
            val scheme = "http://"
            val faded = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f)
            SelectionContainer {
                Text(
                    text = buildAnnotatedString {
                        if (url.startsWith(scheme)) {
                            withStyle(SpanStyle(color = faded, fontWeight = FontWeight.Normal)) { append(scheme) }
                            append(url.removePrefix(scheme))
                        } else {
                            append(url)
                        }
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(stringResource(R.string.transfer_steps), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Note() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.transfer_note), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.transfer_screen_on),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReceivedRow(item: TransferItem) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, item.size)
    val status = when (item.status) {
        TransferStatus.RECEIVING -> stringResource(
            R.string.transfer_status_receiving,
            if (item.size > 0) (item.received * 100 / item.size).toInt() else 0,
        )
        TransferStatus.IMPORTING -> stringResource(R.string.transfer_status_importing)
        TransferStatus.IMPORTED -> stringResource(R.string.transfer_status_imported)
        TransferStatus.DUPLICATE -> stringResource(R.string.transfer_status_duplicate)
        TransferStatus.UNSUPPORTED -> stringResource(R.string.transfer_status_unsupported)
        TransferStatus.TOO_LARGE ->
            stringResource(R.string.transfer_status_too_large, (TransferRules.MAX_FILE_BYTES / (1024 * 1024)).toInt())
        TransferStatus.NO_SPACE -> stringResource(R.string.transfer_status_no_space)
        TransferStatus.INTERRUPTED -> stringResource(R.string.transfer_status_interrupted)
        TransferStatus.FAILED -> item.message?.let { stringResource(R.string.transfer_status_failed_reason, it) }
            ?: stringResource(R.string.transfer_status_failed)
    }
    val (icon, tint) = when (item.status) {
        TransferStatus.IMPORTED -> Icons.Rounded.CheckCircle to MaterialTheme.colorScheme.primary
        TransferStatus.DUPLICATE -> Icons.AutoMirrored.Rounded.LibraryBooks to MaterialTheme.colorScheme.onSurfaceVariant
        TransferStatus.UNSUPPORTED, TransferStatus.TOO_LARGE, TransferStatus.NO_SPACE,
        TransferStatus.INTERRUPTED, TransferStatus.FAILED ->
            Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
        TransferStatus.RECEIVING, TransferStatus.IMPORTING -> Icons.Rounded.Router to MaterialTheme.colorScheme.onSurfaceVariant
    }
    ListItem(
        headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text("$status · $size", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingContent = { StatusIcon(item, icon, tint) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.clip(MaterialTheme.shapes.large),
    )
}

@Composable
private fun StatusIcon(item: TransferItem, icon: ImageVector, tint: Color) {
    when (item.status) {
        TransferStatus.RECEIVING -> CircularProgressIndicator(
            progress = { if (item.size > 0) item.received.toFloat() / item.size else 0f },
            modifier = Modifier.size(24.dp),
        )
        TransferStatus.IMPORTING -> CircularProgressIndicator(Modifier.size(24.dp))
        else -> Icon(icon, contentDescription = null, tint = tint)
    }
}
