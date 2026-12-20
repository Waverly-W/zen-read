package com.zenread.feature.library.detail

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.zenread.core.model.Book
import com.zenread.data.library.export.BookExports
import com.zenread.data.library.export.ExportException
import com.zenread.data.library.export.ExportFormat
import com.zenread.data.library.export.ExportTarget
import com.zenread.feature.library.R

/** `ACTION_CREATE_DOCUMENT` whose MIME type comes with each launch, unlike `CreateDocument`. */
internal class CreateExportDocument : ActivityResultContract<ExportTarget, Uri?>() {
    override fun createIntent(context: Context, input: ExportTarget): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType)
            .putExtra(Intent.EXTRA_TITLE, input.fileName)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

/** Choosing what to export the book as (docs/book-export.md §2). */
@Composable
internal fun ExportChoiceDialog(book: Book, onExport: (ExportFormat) -> Unit, onDismiss: () -> Unit) {
    val choices = BookExports.formatsFor(book.format)
    var chosen by rememberSaveable { mutableStateOf(choices.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.selectableGroup()) {
                    choices.forEach { choice ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = choice == chosen, role = Role.RadioButton) { chosen = choice }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == chosen, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(label(choice, book))
                                Text(
                                    description(choice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onExport(chosen) }) { Text(stringResource(R.string.export_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun label(format: ExportFormat, book: Book): String = when (format) {
    ExportFormat.ORIGINAL -> stringResource(R.string.export_original, book.format.name)
    ExportFormat.EPUB -> stringResource(R.string.export_epub)
    ExportFormat.TXT -> stringResource(R.string.export_txt)
}

@Composable
private fun description(format: ExportFormat): String = when (format) {
    ExportFormat.ORIGINAL -> stringResource(R.string.export_original_hint)
    ExportFormat.EPUB -> stringResource(R.string.export_epub_hint)
    ExportFormat.TXT -> stringResource(R.string.export_txt_hint)
}

/** While a book is exported; dismissing it cancels the export. */
@Composable
internal fun ExportProgressDialog(progress: ExportProgress, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false),
        title = {
            Text(
                stringResource(
                    if (progress.format == ExportFormat.ORIGINAL) R.string.export_copying else R.string.export_converting,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (progress.total > 0) {
                    LinearProgressIndicator(
                        progress = { progress.done.toFloat() / progress.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.export_progress, progress.done, progress.total),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) } },
    )
}

internal fun exportFailureMessage(reason: ExportException.Reason): Int = when (reason) {
    ExportException.Reason.MISSING_FILE -> R.string.export_failed_missing
    ExportException.Reason.UNREADABLE -> R.string.export_failed_unreadable
    ExportException.Reason.WRITE_FAILED -> R.string.export_failed_write
}
