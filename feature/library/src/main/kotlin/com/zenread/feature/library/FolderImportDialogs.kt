package com.zenread.feature.library

import android.content.res.Resources
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.data.library.ImportFailure
import com.zenread.data.library.folder.FolderImportManifest
import com.zenread.data.library.folder.FolderImportManifest.Status
import com.zenread.data.library.folder.FolderImportManifest.StopReason
import com.zenread.data.library.folder.FolderImportProgress
import com.zenread.data.library.folder.FolderPlacement
import com.zenread.data.library.folder.FolderScan
import com.zenread.data.library.folder.SkipReason

/** The dialogs between picking a folder and starting its import (docs/folder-import.md §1.2). */
@Composable
internal fun FolderScanDialogs(
    state: FolderScanState,
    /** The shelf folder on screen, where 「这里」 is; null at the top level. */
    openFolderName: String?,
    onStart: (FolderScan, includeSubfolders: Boolean, FolderPlacement) -> Unit,
    /** Ends the search early and goes on with the books found so far. */
    onStopScan: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        is FolderScanState.Scanning -> {
            val progress = state.progress
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.folder_scan_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(pluralStringResource(R.plurals.folder_scan_found, progress.books, progress.books))
                        // The folder count keeps moving where a slow provider or a big tree has no
                        // books for a while, so the search never looks stuck.
                        Text(
                            pluralStringResource(R.plurals.folder_scan_folders, progress.folders, progress.folders),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (progress.current.isNotEmpty()) {
                            Text(
                                progress.current,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis,
                            )
                        }
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                },
                confirmButton = {
                    if (progress.books > 0) {
                        TextButton(onClick = onStopScan) {
                            Text(pluralStringResource(R.plurals.folder_scan_stop, progress.books, progress.books))
                        }
                    }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folder_cancel)) } },
            )
        }
        is FolderScanState.NoBooks -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.folder_no_books_title)) },
            text = { Text(stringResource(R.string.folder_no_books_body, state.folder)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folder_ok)) } },
        )
        FolderScanState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.folder_scan_failed_title)) },
            text = { Text(stringResource(R.string.folder_scan_failed_body)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folder_ok)) } },
        )
        is FolderScanState.Ready -> FolderConfirmDialog(state.scan, state.freeBytes, openFolderName, onStart, onDismiss)
    }
}

@Composable
private fun FolderConfirmDialog(
    scan: FolderScan,
    freeBytes: Long,
    openFolderName: String?,
    onStart: (FolderScan, Boolean, FolderPlacement) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val hasSubfolders = scan.foldersWithBooks(includeSubfolders = true) > 0
    var includeSubfolders by rememberSaveable { mutableStateOf(true) }
    var placement by rememberSaveable { mutableStateOf(FolderPlacement.MIRROR) }
    val books = scan.books(includeSubfolders)
    val subfolders = scan.foldersWithBooks(includeSubfolders)
    // Without subfolders, mirroring is just one folder.
    val choices = if (subfolders > 0) FolderPlacement.entries else listOf(FolderPlacement.SINGLE_FOLDER, FolderPlacement.HERE)
    val chosen = if (placement in choices) placement else FolderPlacement.SINGLE_FOLDER
    // Copies are briefly doubled while a book is converted or hashed.
    val needed = (scan.totalBytes(includeSubfolders) * 1.2).toLong()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_confirm_title, scan.rootName)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (books.isNotEmpty()) {
                    val formats = scan.formats(includeSubfolders).joinToString(" · ") { (label, count) -> "$label $count" }
                    Text(pluralStringResource(R.plurals.folder_confirm_books, books.size, books.size, formats))
                } else {
                    Text(stringResource(R.string.folder_confirm_top_empty), color = MaterialTheme.colorScheme.error)
                }
                val secondary = MaterialTheme.colorScheme.onSurfaceVariant
                val small = MaterialTheme.typography.bodySmall
                if (subfolders > 0) {
                    Text(pluralStringResource(R.plurals.folder_confirm_subfolders, subfolders, subfolders), style = small, color = secondary)
                }
                scan.skipped(includeSubfolders, SkipReason.OTHER).takeIf { it > 0 }?.let {
                    Text(pluralStringResource(R.plurals.folder_confirm_other, it, it), style = small, color = secondary)
                }
                scan.skipped(includeSubfolders, SkipReason.SMALL_TXT).takeIf { it > 0 }?.let {
                    Text(pluralStringResource(R.plurals.folder_confirm_small_txt, it, it), style = small, color = secondary)
                }
                if (scan.stopped) {
                    Text(stringResource(R.string.folder_confirm_stopped), style = small, color = secondary)
                }
                if (scan.truncated) {
                    Text(stringResource(R.string.folder_confirm_truncated, FolderScan.MAX_BOOKS), style = small, color = secondary)
                }
                if (needed > freeBytes) {
                    Text(
                        stringResource(
                            R.string.folder_confirm_space,
                            Formatter.formatShortFileSize(context, needed),
                            Formatter.formatShortFileSize(context, freeBytes),
                        ),
                        style = small,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (hasSubfolders) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .toggleable(value = includeSubfolders, role = Role.Checkbox) { includeSubfolders = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = includeSubfolders, onCheckedChange = null)
                        Text(stringResource(R.string.folder_confirm_subfolders_switch), modifier = Modifier.padding(start = 12.dp))
                    }
                }
                Text(
                    stringResource(R.string.folder_confirm_place),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                Column(Modifier.selectableGroup()) {
                    choices.forEach { choice ->
                        val label = when (choice) {
                            FolderPlacement.MIRROR -> stringResource(R.string.folder_place_mirror)
                            FolderPlacement.SINGLE_FOLDER -> stringResource(R.string.folder_place_single, scan.rootName)
                            FolderPlacement.HERE -> openFolderName?.let { stringResource(R.string.folder_place_here_folder, it) }
                                ?: stringResource(R.string.folder_place_here_root)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = choice == chosen, role = Role.RadioButton) { placement = choice }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == chosen, onClick = null)
                            Text(label, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(scan, includeSubfolders, chosen) }, enabled = books.isNotEmpty()) {
                Text(pluralStringResource(R.plurals.folder_confirm_start, books.size, books.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folder_cancel)) } },
    )
}

/** The running folder import, at the top of the shelf (docs/folder-import.md §1.3). */
@Composable
internal fun FolderImportCard(progress: FolderImportProgress, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.folder_progress, progress.rootName, progress.done, progress.total),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (progress.total > 0) {
                    LinearProgressIndicator(
                        progress = { progress.done.toFloat() / progress.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                progress.current?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.folder_progress_cancel)) }
        }
    }
}

/** The one-line result for the snackbar (docs/folder-import.md §1.4). */
internal fun FolderImportManifest.message(res: Resources): String {
    val counts = buildList {
        count(Status.IMPORTED).takeIf { it > 0 }?.let { add(res.getQuantityString(R.plurals.folder_result_imported, it, it)) }
        count(Status.DUPLICATE).takeIf { it > 0 }?.let { add(res.getQuantityString(R.plurals.folder_result_duplicates, it, it)) }
        count(Status.FAILED).takeIf { it > 0 }?.let { add(res.getQuantityString(R.plurals.folder_result_failed, it, it)) }
    }.joinToString(" · ").ifEmpty { res.getString(R.string.folder_result_nothing) }
    return when (stop) {
        null -> res.getString(R.string.folder_result_done, counts)
        StopReason.CANCELLED -> res.getString(R.string.folder_result_cancelled, counts)
        StopReason.UNREACHABLE -> res.getString(R.string.folder_result_unreachable, counts)
        StopReason.NO_SPACE -> res.getString(R.string.folder_result_no_space, counts)
    }
}

/** Whether the result panel has more to say than the snackbar. */
internal val FolderImportManifest.hasDetails: Boolean
    get() = count(Status.FAILED) > 0 || count(Status.DUPLICATE) > 0 || skippedSmallTxt > 0 || count(Status.PENDING) > 0

/** Files that failed and books already on the shelf (docs/folder-import.md §1.4). */
@Composable
internal fun FolderImportResultSheet(result: FolderImportManifest, onOpenBook: (Long) -> Unit, onDismiss: () -> Unit) {
    val res = LocalContext.current.resources
    val failed = remember(result) { result.entries.filter { it.status == Status.FAILED } }
    val duplicates = remember(result) { result.entries.filter { it.status == Status.DUPLICATE } }
    val notReached = result.count(Status.PENDING)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.folder_result_title, result.rootName), style = MaterialTheme.typography.titleLarge)
                    Text(result.message(res), style = MaterialTheme.typography.bodyMedium)
                    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
                    if (notReached > 0) {
                        Text(pluralStringResource(R.plurals.folder_result_not_reached, notReached, notReached), color = secondary)
                    }
                    if (result.skippedSmallTxt > 0) {
                        Text(
                            pluralStringResource(R.plurals.folder_confirm_small_txt, result.skippedSmallTxt, result.skippedSmallTxt),
                            color = secondary,
                        )
                    }
                }
            }
            if (failed.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.folder_result_section_failed)) }
                items(failed, key = { "f" + it.documentId }) { entry ->
                    ListItem(
                        headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(listOfNotNull(entry.dir.ifEmpty { null }, failureText(entry.failure)).joinToString(" · "))
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    )
                }
            }
            if (duplicates.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.folder_result_section_duplicates)) }
                items(duplicates, key = { "d" + it.documentId }) { entry ->
                    val bookId = entry.bookId
                    ListItem(
                        headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = entry.dir.takeIf { it.isNotEmpty() }?.let { dir -> { Text(dir) } },
                        modifier = if (bookId != null) Modifier.clickable { onOpenBook(bookId) } else Modifier,
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Column {
        HorizontalDivider(Modifier.padding(top = 12.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun failureText(failure: ImportFailure?): String = stringResource(
    when (failure) {
        ImportFailure.ENCRYPTED -> R.string.folder_failure_encrypted
        ImportFailure.UNREADABLE -> R.string.folder_failure_unreadable
        ImportFailure.MISSING -> R.string.folder_failure_missing
        ImportFailure.NO_SPACE -> R.string.folder_failure_no_space
        ImportFailure.OTHER, null -> R.string.folder_failure_other
    },
)
