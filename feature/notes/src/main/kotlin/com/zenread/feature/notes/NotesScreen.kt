package com.zenread.feature.notes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.AnnotationEditorSheet
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.component.OnTabReselected
import com.zenread.core.designsystem.component.SearchableTopBar
import com.zenread.core.designsystem.component.StayAtTop
import com.zenread.core.designsystem.component.floatingBottomPadding
import com.zenread.core.designsystem.component.returnToTop
import com.zenread.core.model.Annotation
import com.zenread.feature.quotecard.QuoteCardContent
import com.zenread.feature.quotecard.QuoteCardSheet
import com.zenread.feature.quotecard.R as QuoteCardR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun NotesScreen(
    onOpen: (bookId: Long, cfi: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NotesViewModel = hiltViewModel(),
    // "Chat with my highlights" (docs/highlight-chat.md); no button when null.
    onOpenHighlightChat: (() -> Unit)? = null,
    /** Shown above the notes, e.g. the daily-review entry card (supplied by the app). */
    header: @Composable () -> Unit = {},
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val editing by viewModel.editing.collectAsStateWithLifecycle()
    val knownTags by viewModel.knownTags.collectAsStateWithLifecycle()
    val colorNames by viewModel.colorNames.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var namingColors by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val closeSearch = {
        // The search field stays on screen while it fades out; without this so would the keyboard.
        focusManager.clearFocus()
        searching = false
        viewModel.setQuery("")
    }
    BackHandler(enabled = searching) { closeSearch() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val savedMessage = stringResource(R.string.notes_exported)
    val failedMessage = stringResource(R.string.notes_export_failed)

    val deletedMessage = stringResource(R.string.notes_deleted)
    val undoLabel = stringResource(R.string.notes_undo)
    LaunchedEffect(viewModel) {
        viewModel.deleted.collectLatest { annotation ->
            val result = snackbar.showSnackbar(deletedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) viewModel.restore(annotation)
        }
    }

    // Markdown waiting for the user to pick a file location.
    var pendingExport by remember { mutableStateOf<String?>(null) }
    // Highlight being turned into a quote card.
    var quoteCard by remember { mutableStateOf<QuoteCardContent?>(null) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val text = pendingExport
        pendingExport = null
        if (uri == null || text == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = writeText(context, uri, text)
            snackbar.showSnackbar(if (ok) savedMessage else failedMessage)
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    OnTabReselected { listState.returnToTop(scrollBehavior) }
    val motion = MaterialTheme.motionScheme
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            val current = library
            // Opaque, so the list does not show through the filter row when it scrolls under it;
            // the app bar keeps the same color when collapsed so the two never differ.
            val barColor = MaterialTheme.colorScheme.surface
            Column(Modifier.background(barColor)) {
                SearchableTopBar(
                    searching = searching,
                    searchBar = { NotesSearchBar(query = searchQuery, onQueryChange = viewModel::setQuery, onClose = closeSearch) },
                ) {
                    LargeFlexibleTopAppBar(
                        title = { Text(stringResource(R.string.notes_title)) },
                        actions = {
                            if (current?.hasAny == true) {
                                IconButton(onClick = { searching = true }) {
                                    Icon(Icons.Rounded.Search, stringResource(R.string.notes_search))
                                }
                            }
                            onOpenHighlightChat?.let { open ->
                                IconButton(onClick = open) { Icon(Icons.Rounded.AutoAwesome, stringResource(R.string.notes_highlight_chat)) }
                            }
                            NotesMenu(onNameColors = { namingColors = true })
                        },
                        scrollBehavior = scrollBehavior,
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor, scrolledContainerColor = barColor),
                    )
                }
                if (current?.hasAny == true) {
                    NotesFilterBar(
                        library = current,
                        colorNames = colorNames,
                        onToggleBook = viewModel::toggleBook,
                        onToggleColor = viewModel::toggleColor,
                        onToggleTag = viewModel::toggleTag,
                        onNotesOnly = viewModel::setNotesOnly,
                        onClear = viewModel::clearFilters,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val current = library
        val list = current?.groups
        // Closing the search brings the review card and other books back above the ones found.
        StayAtTop(
            content = remember(current, searching) { current?.to(searching) },
            order = current?.filter,
            atTop = { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 },
            toTop = { listState.requestScrollToItem(0) },
        )
        when {
            current == null || list == null ->
                Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            !current.hasAny -> EmptyState(
                icon = Icons.Rounded.EditNote,
                title = stringResource(R.string.notes_empty_title),
                body = stringResource(R.string.notes_empty_body),
                modifier = Modifier.padding(padding),
            )
            list.isEmpty() -> EmptyState(
                icon = Icons.Rounded.SearchOff,
                title = stringResource(R.string.notes_filtered_empty_title),
                body = stringResource(R.string.notes_filtered_empty_body),
                modifier = Modifier.padding(padding),
                action = {
                    TextButton(onClick = { viewModel.clearFilters(); closeSearch() }) {
                        Text(stringResource(R.string.notes_filtered_clear))
                    }
                },
            )
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding() + floatingBottomPadding(own = 24.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The daily-review card belongs to the whole library, not to a filtered view.
                if (!searching && !current.filter.isActive) {
                    item(key = "header", contentType = "header-slot") { header() }
                }
                list.forEach { group ->
                    item(key = "book-${group.book.id}", contentType = "header") {
                        BookHeader(
                            group = group,
                            modifier = Modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                            onShare = { share(context, group.book.title, viewModel.markdown(group)) },
                            onSave = {
                                pendingExport = viewModel.markdown(group)
                                saveFile.launch(viewModel.fileName(group))
                            },
                        )
                    }
                    items(group.annotations, key = { it.id }, contentType = { "note" }) { annotation ->
                        NoteCard(
                            annotation = annotation,
                            modifier = Modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                            onOpen = { onOpen(annotation.bookId, annotation.cfi) },
                            onEdit = { viewModel.edit(annotation) },
                            onEditTags = { viewModel.edit(annotation, focusTags = true) },
                            onTag = viewModel::showTag,
                            onDelete = { viewModel.delete(annotation) },
                            onShareCard = {
                                quoteCard = QuoteCardContent(
                                    quote = annotation.text,
                                    note = annotation.note,
                                    chapter = annotation.chapter,
                                    bookTitle = group.book.title,
                                    author = group.book.author,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    editing?.let { request ->
        val annotation = request.annotation
        AnnotationEditorSheet(
            quote = annotation.text,
            initialNote = annotation.note.orEmpty(),
            initialTags = annotation.tags,
            knownTags = knownTags,
            accent = hexColor(annotation.color),
            onSave = { note, tags -> viewModel.save(annotation, note, tags) },
            onDismiss = viewModel::dismissEditor,
            focusTags = request.focusTags,
        )
    }

    if (namingColors) {
        ColorNamesDialog(
            names = colorNames,
            onSave = { viewModel.setColorNames(it); namingColors = false },
            onDismiss = { namingColors = false },
        )
    }

    quoteCard?.let { content ->
        QuoteCardSheet(content = content, onDismiss = { quoteCard = null })
    }
}

@Composable
private fun NotesMenu(onNameColors: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.notes_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.notes_color_names)) },
                leadingIcon = { Icon(Icons.Rounded.Palette, null) },
                onClick = { open = false; onNameColors() },
            )
        }
    }
}

@Composable
private fun BookHeader(group: BookNotes, onShare: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                group.book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                pluralStringResource(R.plurals.notes_count, group.annotations.size, group.annotations.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Rounded.MoreVert, stringResource(R.string.notes_export))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_share_markdown)) },
                    leadingIcon = { Icon(Icons.Rounded.IosShare, null) },
                    onClick = { menu = false; onShare() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_save_markdown)) },
                    leadingIcon = { Icon(Icons.Rounded.SaveAlt, null) },
                    onClick = { menu = false; onSave() },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    annotation: Annotation,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onEditTags: () -> Unit,
    onTag: (String) -> Unit,
    onDelete: () -> Unit,
    onShareCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(Modifier.combinedClickable(onClick = onOpen, onLongClick = { menu = true })) {
            Row(Modifier.height(IntrinsicSize.Min).padding(16.dp)) {
                Box(
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(hexColor(annotation.color)),
                )
                Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (annotation.chapter.isNotBlank()) {
                        Text(
                            annotation.chapter,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(annotation.text.trim(), style = MaterialTheme.typography.bodyLarge)
                    annotation.note?.takeIf { it.isNotBlank() }?.let { note ->
                        Text(
                            note,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (annotation.tags.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            annotation.tags.forEach { tag ->
                                val show = stringResource(R.string.notes_tag_show, tag)
                                SuggestionChip(
                                    onClick = { onTag(tag) },
                                    label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.semantics { contentDescription = show },
                                )
                            }
                        }
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_edit)) },
                    leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
                    onClick = { menu = false; onEdit() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_edit_tags)) },
                    leadingIcon = { Icon(Icons.Rounded.Sell, null) },
                    onClick = { menu = false; onEditTags() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(QuoteCardR.string.quotecard_action)) },
                    leadingIcon = { Icon(Icons.Rounded.FormatQuote, null) },
                    onClick = { menu = false; onShareCard() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_delete)) },
                    leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

private fun hexColor(hex: String) = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0xF6C945))

private fun share(context: Context, title: String, markdown: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, markdown)
    }
    context.startActivity(Intent.createChooser(send, title))
}

private suspend fun writeText(context: Context, uri: Uri, text: String): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("no stream")
    }.isSuccess
}
