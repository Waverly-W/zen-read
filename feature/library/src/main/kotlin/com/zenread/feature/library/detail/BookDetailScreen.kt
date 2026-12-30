package com.zenread.feature.library.detail

import android.content.res.Resources
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import coil3.compose.AsyncImage
import com.zenread.core.designsystem.component.coverOutline
import com.zenread.core.model.Book
import com.zenread.data.library.BookReading
import com.zenread.feature.library.FolderPickerDialog
import com.zenread.feature.library.FolderTree
import com.zenread.feature.library.R
import com.zenread.feature.pdftext.PdfTextHost
import com.zenread.feature.pdftext.PdfTextRow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** The detail page of [bookId]: information, reading statistics, editing. */
@Serializable
data class BookDetailKey(val bookId: Long) : NavKey

@Composable
fun BookDetailScreen(
    bookId: Long,
    onBack: () -> Unit,
    onRead: (Long) -> Unit,
    /** Opens a PDF's text version or the other way round (docs/pdf-reflow.md §5). */
    onOpenBookAt: (bookId: Long, cfi: String?) -> Unit,
    /** Opens 重新分章; offered for books made from a TXT. */
    onRechapter: (Long) -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel<BookDetailViewModel, BookDetailViewModel.Factory>(
        key = "book-detail-$bookId",
        creationCallback = { it.create(bookId) },
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val reading by viewModel.reading.collectAsStateWithLifecycle()
    val marks by viewModel.marks.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val commentsPanel by viewModel.commentsPanel.collectAsStateWithLifecycle()
    val canRechapter by viewModel.canRechapter.collectAsStateWithLifecycle()
    val tree = remember(groups) { FolderTree(groups) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val exportProgress by viewModel.export.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val saveFile = rememberLauncherForActivityResult(CreateExportDocument(), viewModel::export)
    LaunchedEffect(viewModel) {
        viewModel.exportEvents.collect { event ->
            when (event) {
                is ExportEvent.ChooseFile -> saveFile.launch(event.target)
                ExportEvent.Done -> snackbar.showSnackbar(resources.getString(R.string.export_done))
                is ExportEvent.Failed -> snackbar.showSnackbar(resources.getString(exportFailureMessage(event.reason)))
            }
        }
    }

    // Deleted here or by sync: nothing left to show.
    LaunchedEffect(state) { if (state == DetailState.Gone) onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.detail_back))
                    }
                },
                actions = {
                    if (state is DetailState.Shown) {
                        IconButton(onClick = { exporting = true }) {
                            Icon(Icons.Rounded.IosShare, stringResource(R.string.export_title))
                        }
                        IconButton(onClick = { editing = true }) {
                            Icon(Icons.Rounded.Edit, stringResource(R.string.detail_edit))
                        }
                        IconButton(onClick = { deleting = true }) {
                            Icon(Icons.Rounded.Delete, stringResource(R.string.library_delete_confirm))
                        }
                    }
                },
            )
        },
    ) { padding ->
        when (val current = state) {
            DetailState.Loading, DetailState.Gone ->
                Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            is DetailState.Shown -> {
                val book = current.book
                val folderPath = tree.pathLabel(tree.folderOf(book))
                Column(
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(padding)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                ) {
                    Header(book)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { moving = true },
                            label = {
                                Text(
                                    folderPath.ifEmpty { stringResource(R.string.library_shelf_ungrouped) },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null) },
                        )
                        FilterChip(
                            selected = book.hidden,
                            onClick = { viewModel.setHidden(!book.hidden) },
                            label = { Text(stringResource(R.string.detail_private)) },
                            leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        )
                        if (canRechapter) {
                            AssistChip(
                                onClick = { onRechapter(book.id) },
                                label = { Text(stringResource(R.string.rechapter_title)) },
                                leadingIcon = { Icon(Icons.Rounded.FormatListNumbered, contentDescription = null) },
                            )
                        }
                    }
                    ProgressSection(book, reading, onRead = { onRead(book.id) })
                    PdfTextRow(book, book.lastLocation)
                    commentsPanel?.let { panel ->
                        BookCommentsSection(
                            panel = panel,
                            onEnabled = viewModel::setCommentsEnabled,
                            onLookahead = viewModel::setCommentsLookahead,
                            onClear = viewModel::clearComments,
                        )
                    }
                    HorizontalDivider()
                    Facts(book, current.fileSize, reading, marks)
                }
            }
        }
    }

    val book = (state as? DetailState.Shown)?.book ?: return
    PdfTextHost(book, onOpen = onOpenBookAt)
    if (editing) {
        EditDialog(
            book = book,
            onSave = { title, author ->
                viewModel.updateMetadata(title, author)
                editing = false
            },
            onDismiss = { editing = false },
        )
    }
    if (exporting) {
        ExportChoiceDialog(
            book = book,
            onExport = { format ->
                exporting = false
                viewModel.chooseExportFile(format)
            },
            onDismiss = { exporting = false },
        )
    }
    exportProgress?.let { ExportProgressDialog(it, onCancel = viewModel::cancelExport) }
    if (moving) {
        FolderPickerDialog(
            title = stringResource(R.string.library_move_title),
            subtitle = book.title,
            tree = tree,
            current = book.groupId,
            onPick = { viewModel.moveToGroup(it); moving = false },
            onCreate = { viewModel.moveToNewGroup(it); moving = false },
            onDismiss = { moving = false },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
            title = { Text(stringResource(R.string.library_delete_title)) },
            text = { Text(stringResource(R.string.library_delete_body, book.title)) },
            confirmButton = {
                TextButton(onClick = { deleting = false; viewModel.delete() }) {
                    Text(stringResource(R.string.library_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun Header(book: Book) {
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        val shape = MaterialTheme.shapes.medium
        val coverModifier = Modifier.width(112.dp).aspectRatio(2f / 3f).coverOutline(shape).clip(shape)
        if (book.coverPath != null) {
            AsyncImage(
                model = File(book.coverPath!!),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = coverModifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        } else {
            Box(
                coverModifier.background(MaterialTheme.colorScheme.secondaryContainer).padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    book.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    textAlign = TextAlign.Center,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            Text(book.title, style = MaterialTheme.typography.headlineSmall)
            Text(
                book.author.ifBlank { stringResource(R.string.detail_unknown_author) },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProgressSection(book: Book, reading: BookReading?, onRead: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val finished = reading?.finishedAt != null
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    finished -> stringResource(R.string.detail_finished)
                    book.progress > 0f -> stringResource(R.string.detail_progress, (book.progress * 100).roundToInt())
                    else -> stringResource(R.string.detail_unread)
                },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
        }
        LinearProgressIndicator(
            progress = { if (finished) 1f else book.progress },
            modifier = Modifier.fillMaxWidth(),
            drawStopIndicator = {},
        )
        Button(onClick = onRead, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.MenuBook, contentDescription = null)
            Text(
                stringResource(if (book.lastReadAt == null) R.string.detail_start else R.string.detail_continue),
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun Facts(book: Book, fileSize: Long?, reading: BookReading?, marks: MarkCounts) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val date = { millis: Long ->
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "yMMMd"), locale).format(Date(millis))
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Fact(R.string.detail_read_time, resources.formatDuration(reading?.readMs ?: 0))
            if ((reading?.listenMs ?: 0) > 0) {
                Fact(R.string.detail_listen_time, resources.formatDuration(reading!!.listenMs))
            }
            reading?.firstReadAt?.let { Fact(R.string.detail_started, date(it)) }
            reading?.finishedAt?.let { Fact(R.string.detail_finished_on, date(it)) }
            Fact(R.string.detail_notes, resources.getQuantityString(R.plurals.detail_count, marks.notes, marks.notes))
            Fact(
                R.string.detail_bookmarks,
                resources.getQuantityString(R.plurals.detail_count, marks.bookmarks, marks.bookmarks),
            )
            Fact(R.string.detail_added, date(book.createdAt))
            Fact(
                R.string.detail_file,
                if (fileSize != null) {
                    "${book.format.name} · ${Formatter.formatShortFileSize(context, fileSize)}"
                } else {
                    stringResource(R.string.detail_file_not_downloaded, book.format.name)
                },
            )
        }
    }
}

@Composable
private fun Fact(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun EditDialog(book: Book, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable { mutableStateOf(book.title) }
    var author by rememberSaveable { mutableStateOf(book.author) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.detail_title_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it },
                    label = { Text(stringResource(R.string.detail_author_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.detail_edit_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title, author) }, enabled = title.isNotBlank()) {
                Text(stringResource(R.string.library_group_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/** "1 小时 23 分" style, rounded down to minutes; "不到 1 分钟" for a few seconds. */
private fun Resources.formatDuration(ms: Long): String {
    val minutes = ms.coerceAtLeast(0) / 60_000
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours > 0 && rest > 0 -> getString(R.string.detail_duration_hm, hours, rest)
        hours > 0 -> getString(R.string.detail_duration_h, hours)
        minutes == 0L && ms > 0 -> getString(R.string.detail_duration_under_minute)
        else -> getString(R.string.detail_duration_m, minutes)
    }
}
