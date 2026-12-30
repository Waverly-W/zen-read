package com.zenread.feature.pdftext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.library.pdftext.PdfTextException

/**
 * 「重排成文字版」 / 「看文字版」 for a PDF and 「看原版 PDF」 for a text version made from one
 * (docs/pdf-reflow.md §5); nothing for other books. [cfi] is the place on screen in [book].
 */
@Composable
fun PdfTextRow(
    book: Book,
    cfi: String?,
    modifier: Modifier = Modifier,
    viewModel: PdfTextViewModel = hiltViewModel(),
) {
    if (book.format != BookFormat.PDF && book.format != BookFormat.EPUB) return
    val other by remember(viewModel, book.fileHash) { viewModel.other(book) }.collectAsStateWithLifecycle(null)
    val isPdf = book.format == BookFormat.PDF
    val linked = other
    if (!isPdf && linked == null) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(
                when {
                    !isPdf -> R.string.pdf_text_original_hint
                    linked != null -> R.string.pdf_text_open_hint
                    else -> R.string.pdf_text_convert_hint
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { if (linked != null) viewModel.openOther(book, linked, cfi) else viewModel.ask(book, cfi) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(
                    when {
                        !isPdf -> R.string.pdf_text_original
                        linked != null -> R.string.pdf_text_open
                        else -> R.string.pdf_text_convert
                    },
                ),
            )
        }
    }
}

/**
 * The dialogs behind [PdfTextRow]. Kept apart from it, on the screen itself, because the row sits
 * in a sheet the user may close. [onOpen] goes to the other book.
 */
@Composable
fun PdfTextHost(book: Book?, onOpen: (bookId: Long, cfi: String?) -> Unit, viewModel: PdfTextViewModel = hiltViewModel()) {
    val currentOnOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(viewModel) { viewModel.open.collect { currentOnOpen(it.bookId, it.cfi) } }
    LaunchedEffect(viewModel, book?.fileHash) { if (book?.format == BookFormat.EPUB) viewModel.recognize(book) }

    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val current = state) {
        null -> Unit
        is PdfTextState.Confirm -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            title = { Text(stringResource(R.string.pdf_text_convert)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.pdf_text_confirm))
                    Text(stringResource(R.string.pdf_text_confirm_limits))
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.convert(current.pdf, current.cfi) }) { Text(stringResource(R.string.pdf_text_start)) }
            },
            dismissButton = { TextButton(onClick = viewModel::dismiss) { Text(stringResource(android.R.string.cancel)) } },
        )
        is PdfTextState.Running -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.pdf_text_running)) },
            text = {
                KeepScreenOn()
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (current.progress > 0) {
                        LinearProgressIndicator(progress = { current.progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text(
                        stringResource(R.string.pdf_text_running_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::dismiss) { Text(stringResource(android.R.string.cancel)) } },
        )
        is PdfTextState.Failed -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            title = { Text(stringResource(R.string.pdf_text_failed)) },
            text = { Text(stringResource(failureMessage(current.reason))) },
            confirmButton = { TextButton(onClick = viewModel::dismiss) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

/** A long book takes minutes, and the system stops the work soon after the screen goes dark. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

private fun failureMessage(reason: PdfTextException.Reason): Int = when (reason) {
    PdfTextException.Reason.SCANNED -> R.string.pdf_text_failed_scanned
    PdfTextException.Reason.UNREADABLE -> R.string.pdf_text_failed_unreadable
    PdfTextException.Reason.MISSING_FILE -> R.string.pdf_text_failed_missing
    PdfTextException.Reason.OLD_WEBVIEW -> R.string.pdf_text_failed_webview
    PdfTextException.Reason.NO_SPACE -> R.string.pdf_text_failed_space
}
