package com.zenread.feature.library

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.component.OnTabReselected
import com.zenread.core.designsystem.component.StayAtTop
import com.zenread.core.designsystem.component.coverOutline
import com.zenread.core.designsystem.component.floatingBottomPadding
import com.zenread.core.designsystem.component.returnToTop
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.designsystem.motion.rememberLastNonNull
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.core.model.LibrarySort
import java.io.File
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material3.FilledTonalButton
import com.zenread.core.model.LibraryKind
import com.zenread.data.library.folder.FolderImportManifest
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.DriveFolderUpload
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import com.zenread.core.model.LibraryLayout
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import kotlin.math.roundToInt

@Composable
fun LibraryScreen(
    onOpenBook: (Long) -> Unit,
    onOpenDetails: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onOpenWifiTransfer: () -> Unit = {},
    /** Shown after the title (library or folder name), e.g. the sync status dot. */
    titleAccessory: @Composable () -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    // Only the Scaffold content reads [content]; the bars need just [hasBooks], which rarely changes.
    val hasBooks by viewModel.hasBooks.collectAsStateWithLifecycle()
    val content by viewModel.content.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val layout by viewModel.layout.collectAsStateWithLifecycle()
    val tree by viewModel.tree.collectAsStateWithLifecycle()
    val path by viewModel.path.collectAsStateWithLifecycle()
    val shelf by viewModel.shelf.collectAsStateWithLifecycle()
    val privateLocked by viewModel.privateShelfLocked.collectAsStateWithLifecycle()
    val hasArticles by viewModel.hasArticles.collectAsStateWithLifecycle()
    val kind by viewModel.kind.collectAsStateWithLifecycle()
    val onPrivateShelf = shelf == ShelfFilter.Private
    val folder = path.lastOrNull()
    val openPrivateShelf = rememberPrivateShelfOpener(privateLocked) { viewModel.showShelf(ShelfFilter.Private) }
    var moving by remember { mutableStateOf<Book?>(null) }
    var renaming by remember { mutableStateOf<BookGroup?>(null) }
    var movingFolder by remember { mutableStateOf<BookGroup?>(null) }
    var deletingFolder by remember { mutableStateOf<BookGroup?>(null) }
    var creatingFolder by rememberSaveable { mutableStateOf(false) }
    var addingBooks by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // Selecting several books (docs/shelf-selection.md). Each card and bar reads the selection
    // itself; here only whether there is one, so a tap does not recompose the screen.
    val selection = viewModel.selection.collectAsStateWithLifecycle()
    val selecting by remember(selection) { derivedStateOf { selection.value != null } }
    var selectionDialog by rememberSaveable { mutableStateOf<SelectionDialog?>(null) }
    val closeSearch = {
        // The search field stays on screen while it fades out; without this so would the keyboard.
        focusManager.clearFocus()
        searching = false
        viewModel.setQuery("")
    }
    BackHandler(enabled = searching && !selecting) { closeSearch() }
    BackHandler(enabled = onPrivateShelf && !searching && !selecting) { viewModel.closePrivateShelf() }
    BackHandler(enabled = folder != null && !onPrivateShelf && !searching && !selecting) { viewModel.goUp() }
    BackHandler(enabled = selecting) { viewModel.endSelection() }
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    var pendingDelete by remember { mutableStateOf<Book?>(null) }

    // Many file managers report MOBI/AZW3/FB2 as octet-stream, so accept anything
    // and let the importer reject by extension.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.import(uris)
    }
    val openPicker = { picker.launch(arrayOf("*/*")) }
    // Folder import (docs/folder-import.md): the button offers files or a folder.
    var importMenu by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::scanFolder)
    }
    val folderScan by viewModel.folderScan.collectAsStateWithLifecycle()
    val folderImport by viewModel.folderImport.collectAsStateWithLifecycle()
    var folderResult by remember { mutableStateOf<FolderImportManifest?>(null) }
    val detailsLabel = stringResource(R.string.folder_result_details)
    val busyMessage = stringResource(R.string.folder_busy)

    LaunchedEffect(viewModel) {
        viewModel.summaries.collect { snackbar.showSnackbar(it.message(resources)) }
    }
    LaunchedEffect(viewModel) {
        viewModel.folderResults.collect { result ->
            val action = snackbar.showSnackbar(
                result.message(resources),
                actionLabel = detailsLabel.takeIf { result.hasDetails },
                duration = SnackbarDuration.Long,
            )
            if (action == SnackbarResult.ActionPerformed) folderResult = result
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.folderImportBusy.collect { snackbar.showSnackbar(busyMessage) }
    }

    // One instance each for every card and row, so they skip recomposition when their item is unchanged.
    // Where each shelf was scrolled to, so going back up finds the place left; a folder opened from
    // the shelf always starts at its top.
    val scrollPositions = rememberSaveableStateHolder()
    val folderActions = remember(viewModel, scrollPositions, selection) {
        FolderActions(
            onOpen = { group ->
                LibraryLayout.entries.forEach { scrollPositions.removeState(ShelfFilter.Folder(group.id).scrollKey(it)) }
                viewModel.openFolder(group.id)
            },
            onRename = { group -> renaming = group },
            onMove = { group -> movingFolder = group },
            onDelete = { group -> deletingFolder = group },
            selection = selection,
        )
    }
    val openBook by rememberUpdatedState(onOpenBook)
    val openDetails by rememberUpdatedState(onOpenDetails)
    val bookActions = remember(viewModel, selection, focusManager) {
        BookActions(
            onOpen = { book -> openBook(book.id) },
            onDetails = { book -> openDetails(book.id) },
            onMove = { book -> moving = book },
            onToggleHidden = { book -> viewModel.setHidden(book, !book.hidden) },
            onDelete = { book -> pendingDelete = book },
            onSelect = { book ->
                focusManager.clearFocus() // the keyboard, when selecting among search results
                viewModel.startSelection(book)
            },
            onToggleSelected = viewModel::toggleSelected,
            selection = selection,
        )
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            // Opaque, so covers do not show through the breadcrumb and the filter chips when the
            // list scrolls under them; the app bar keeps the same color so the two never differ.
            val barColor = MaterialTheme.colorScheme.surface
            Column(Modifier.background(barColor)) {
                ShelfTopBar(
                    searching = searching,
                    selecting = selecting,
                    selectionBar = {
                        SelectionTopBar(
                            selection = selection,
                            shown = content?.shown.orEmpty(),
                            onToggleAll = viewModel::toggleAllShown,
                            onClose = viewModel::endSelection,
                        )
                    },
                    searchBar = { SearchTopBar(query = query, onQueryChange = viewModel::setQuery, onClose = closeSearch) },
                ) {
                    LargeFlexibleTopAppBar(
                        title = {
                            when {
                                onPrivateShelf -> Text(stringResource(R.string.library_private_title))
                                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        folder?.name ?: stringResource(R.string.library_title),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    titleAccessory()
                                }
                            }
                        },
                        navigationIcon = {
                            if (onPrivateShelf) {
                                IconButton(onClick = viewModel::closePrivateShelf) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.library_private_close))
                                }
                            } else if (folder != null) {
                                IconButton(onClick = viewModel::goUp) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.library_folder_up))
                                }
                            }
                        },
                        actions = {
                            if (folder != null && !onPrivateShelf) {
                                IconButton(onClick = { addingBooks = true }) {
                                    Icon(Icons.Rounded.LibraryAdd, stringResource(R.string.library_folder_add_books))
                                }
                            }
                            if (hasBooks == true) {
                                IconButton(onClick = { searching = true }) {
                                    Icon(Icons.Rounded.Search, stringResource(R.string.library_search))
                                }
                                LayoutButton(layout = layout, onLayout = viewModel::setLayout)
                                SortButton(sort = sort, onSort = viewModel::setSort)
                            }
                            LibraryMenu(
                                onPrivateShelf = onPrivateShelf,
                                folder = folder,
                                onOpenWifiTransfer = onOpenWifiTransfer,
                                privateLocked = privateLocked,
                                onOpenPrivateShelf = openPrivateShelf,
                                onSetPrivateLocked = viewModel::setPrivateShelfLocked,
                                onNewFolder = { creatingFolder = true },
                                folderActions = folderActions,
                                onSelect = { viewModel.startSelection() },
                            )
                        },
                        scrollBehavior = scrollBehavior,
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor, scrolledContainerColor = barColor),
                    )
                }
                AnimatedVisibility(
                    visible = path.isNotEmpty() && !onPrivateShelf,
                    enter = ZenMotion.expand,
                    exit = ZenMotion.collapse,
                ) {
                    rememberLastNonNull(path.takeIf { it.isNotEmpty() })?.let { shown ->
                        FolderBreadcrumb(path = shown, onOpen = viewModel::openFolder)
                    }
                }
                if (hasArticles) KindFilter(kind = kind, onKind = viewModel::setKind)
                AnimatedVisibility(folderImport != null, enter = ZenMotion.expand, exit = ZenMotion.collapse) {
                    rememberLastNonNull(folderImport)?.let { FolderImportCard(it, onCancel = viewModel::cancelFolderImport) }
                }
                AnimatedVisibility(importing && folderImport == null, enter = ZenMotion.expand, exit = ZenMotion.collapse) {
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(
                selection = selection,
                onMove = { selectionDialog = SelectionDialog.MOVE },
                onSetHidden = viewModel::setSelectedHidden,
                onDelete = { selectionDialog = SelectionDialog.DELETE },
            )
        },
        floatingActionButton = {
            if (!selecting) Box {
                ExtendedFloatingActionButton(
                    onClick = { importMenu = true },
                    icon = {
                        // Collapsed, the button shows only the icon, so the icon carries the label.
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = if (hasBooks == true) stringResource(R.string.library_import) else null,
                        )
                    },
                    text = { Text(stringResource(R.string.library_import)) },
                    expanded = hasBooks != true,
                )
                ImportMenu(
                    expanded = importMenu,
                    onFiles = {
                        importMenu = false
                        openPicker()
                    },
                    onFolder = {
                        importMenu = false
                        folderPicker.launch(null)
                    },
                    onDismiss = { importMenu = false },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val motion = MaterialTheme.motionScheme
        val slide = with(LocalDensity.current) { SHELF_SLIDE.roundToPx() }
        // Each shelf is its own page: into a folder it comes from the right, back out from the left.
        AnimatedContent(
            targetState = content,
            transitionSpec = {
                val from = initialState
                val to = targetState
                when {
                    from == null || to == null || from.depth == to.depth -> ZenMotion.fadeThrough(motion)
                    to.depth > from.depth -> ZenMotion.forward(motion, slide)
                    else -> ZenMotion.back(motion, slide)
                }
            },
            contentKey = { it?.let { shown -> ShelfPage(shown.shelf, shown.view, layout) } },
            label = "shelf",
        ) { page ->
            when (page?.view) {
                null -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
                ShelfView.NO_BOOKS -> EmptyState(
                    icon = Icons.Rounded.AutoStories,
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(R.string.library_empty_body),
                    modifier = Modifier.padding(padding),
                )
                ShelfView.EMPTY_SHELF -> if (page.shelf == ShelfFilter.Private) {
                    EmptyState(
                        icon = Icons.Rounded.Lock,
                        title = stringResource(R.string.library_private_empty_title),
                        body = stringResource(R.string.library_private_empty_body),
                        modifier = Modifier.padding(padding),
                    )
                } else {
                    EmptyState(
                        icon = Icons.Rounded.FolderOpen,
                        title = stringResource(R.string.library_shelf_empty_title),
                        body = stringResource(R.string.library_shelf_empty_body),
                        modifier = Modifier.padding(padding),
                        action = if (page.shelf is ShelfFilter.Folder && page.hasBooks) {
                            {
                                FilledTonalButton(onClick = { addingBooks = true }) {
                                    Icon(Icons.Rounded.LibraryAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(stringResource(R.string.library_folder_add_books), modifier = Modifier.padding(start = 8.dp))
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                ShelfView.NO_MATCH -> EmptyState(
                    icon = Icons.Rounded.SearchOff,
                    title = stringResource(R.string.library_search_empty_title),
                    body = stringResource(R.string.library_search_empty_body, page.order.query),
                    modifier = Modifier.padding(padding),
                )
                ShelfView.LIST -> scrollPositions.SaveableStateProvider(page.shelf.scrollKey(layout)) {
                    ShelfList(
                        content = page,
                        layout = layout,
                        // Recently read, from every folder: only on the top level, and not while searching or selecting.
                        showRecent = page.shelf == ShelfFilter.Root && !searching && !selecting && page.order.query.isEmpty() && page.recent.isNotEmpty(),
                        padding = padding,
                        bookActions = bookActions,
                        folderActions = folderActions,
                        scrollBehavior = scrollBehavior,
                        onReselectedAtTop = { if (page.shelf is ShelfFilter.Folder) viewModel.openFolder(null) },
                    )
                }
            }
        }
    }

    val byFolderDefault by viewModel.folderImportByFolder.collectAsStateWithLifecycle()
    folderScan?.let { state ->
        FolderScanDialogs(
            state = state,
            openFolderName = folder?.name?.takeUnless { onPrivateShelf },
            byFolderDefault = byFolderDefault,
            onStart = viewModel::startFolderImport,
            onStopScan = viewModel::stopFolderScan,
            onDismiss = viewModel::dismissFolderScan,
        )
    }
    folderResult?.let { result ->
        FolderImportResultSheet(
            result = result,
            onOpenBook = { id ->
                folderResult = null
                onOpenBook(id)
            },
            onDismiss = { folderResult = null },
        )
    }

    val here = (shelf as? ShelfFilter.Folder)?.id
    moving?.let { book ->
        FolderPickerDialog(
            title = stringResource(R.string.library_move_title),
            subtitle = book.title,
            tree = tree,
            current = book.groupId,
            onPick = { folderId ->
                viewModel.moveBooks(listOf(book.id), folderId)
                moving = null
            },
            createIn = here,
            onCreate = { name ->
                viewModel.moveToNewFolder(book, name, here)
                moving = null
            },
            onDismiss = { moving = null },
        )
    }
    SelectionDialogs(
        dialog = selectionDialog,
        viewModel = viewModel,
        snackbar = snackbar,
        tree = tree,
        here = here,
        onDismiss = { selectionDialog = null },
    )
    movingFolder?.let { group ->
        FolderPickerDialog(
            title = stringResource(R.string.library_folder_move_title, group.name),
            subtitle = null,
            tree = tree,
            current = tree.parentOf(group.id),
            exclude = remember(tree, group.id) { tree.subtree(group.id) },
            onPick = { parentId ->
                viewModel.moveFolder(group, parentId)
                movingFolder = null
            },
            onDismiss = { movingFolder = null },
        )
    }
    if (creatingFolder) {
        FolderNameDialog(
            title = stringResource(R.string.library_folder_new),
            initial = "",
            onConfirm = { name ->
                viewModel.createFolder(name)
                creatingFolder = false
            },
            onDismiss = { creatingFolder = false },
        )
    }
    renaming?.let { group ->
        FolderNameDialog(
            title = stringResource(R.string.library_folder_rename),
            initial = group.name,
            onConfirm = { name ->
                viewModel.renameFolder(group, name)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }
    deletingFolder?.let { group ->
        val parentName = tree.parentOf(group.id)?.let { tree.byId[it]?.name } ?: stringResource(R.string.library_shelf_top)
        DeleteFolderDialog(
            group = group,
            parentName = parentName,
            onConfirm = {
                viewModel.deleteFolder(group)
                deletingFolder = null
            },
            onDismiss = { deletingFolder = null },
        )
    }
    if (addingBooks && folder != null) {
        AddBooksToFolder(
            viewModel = viewModel,
            folder = folder,
            tree = tree,
            onMove = { ids ->
                viewModel.moveBooks(ids, folder.id)
                addingBooks = false
            },
            onDismiss = { addingBooks = false },
        )
    }

    pendingDelete?.let { book ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
            title = { Text(stringResource(R.string.library_delete_title)) },
            text = { Text(stringResource(R.string.library_delete_body, book.title)) },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(book); pendingDelete = null }) {
                    Text(stringResource(R.string.library_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

/** One page of the library: a shelf, what it shows instead of a list if anything, and the list's layout. */
private data class ShelfPage(val shelf: ShelfFilter, val view: ShelfView, val layout: LibraryLayout)

private enum class ShelfView { NO_BOOKS, EMPTY_SHELF, NO_MATCH, LIST }

private val ShelfContent.view: ShelfView
    get() = when {
        !hasBooks && folders.isEmpty() -> ShelfView.NO_BOOKS
        shown.isNotEmpty() || folders.isNotEmpty() -> ShelfView.LIST
        order.query.isEmpty() -> ShelfView.EMPTY_SHELF
        else -> ShelfView.NO_MATCH
    }

/** Names this shelf's saved scroll position; the grid and the list scroll separately. */
private fun ShelfFilter.scrollKey(layout: LibraryLayout): String =
    (if (this == ShelfFilter.Private) "*private" else key) + "/" + layout.name

private val SHELF_SLIDE = 30.dp

/** The folders and books of one shelf, as a cover grid or a list. */
@Composable
private fun ShelfList(
    content: ShelfContent,
    layout: LibraryLayout,
    showRecent: Boolean,
    padding: PaddingValues,
    bookActions: BookActions,
    folderActions: FolderActions,
    scrollBehavior: TopAppBarScrollBehavior,
    /** The open tab was tapped again with the list already at its top. */
    onReselectedAtTop: () -> Unit,
) {
    val contentPadding = PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = padding.calculateTopPadding() + 8.dp,
        bottom = padding.calculateBottomPadding() + floatingBottomPadding(own = 96.dp),
    )
    val showShelfHeader = content.shown.isNotEmpty() || content.folders.isNotEmpty()
    // Changes with what the list holds, so a list at its top stays there when the recent row comes back.
    val listed = remember(content, showRecent) { Any() }
    val motion = MaterialTheme.motionScheme
    when (layout) {
        LibraryLayout.GRID -> {
            val state = rememberLazyGridState()
            StayAtTop(listed, content.order, { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }) {
                state.requestScrollToItem(0)
            }
            OnTabReselected { if (state.canScrollBackward) state.returnToTop(scrollBehavior) else onReselectedAtTop() }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 108.dp),
                state = state,
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (showRecent) {
                    item(key = "recent", span = { GridItemSpan(maxLineSpan) }, contentType = "recent") {
                        RecentSection(content.recent, bookActions, showShelfHeader = showShelfHeader)
                    }
                }
                items(content.folders, key = { "folder:" + it.group.id }, contentType = { "folder" }) { entry ->
                    FolderCard(entry, folderActions, Modifier.shelfItemMotion(this, motion).padding(bottom = GRID_ROW_GAP))
                }
                items(content.shown, key = { it.id }, contentType = { "book" }) { book ->
                    BookCard(book, bookActions, Modifier.shelfItemMotion(this, motion).padding(bottom = GRID_ROW_GAP))
                }
            }
        }
        LibraryLayout.LIST -> {
            val state = rememberLazyListState()
            StayAtTop(listed, content.order, { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }) {
                state.requestScrollToItem(0)
            }
            OnTabReselected { if (state.canScrollBackward) state.returnToTop(scrollBehavior) else onReselectedAtTop() }
            LazyColumn(
                state = state,
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (showRecent) {
                    item(key = "recent", contentType = "recent") {
                        RecentSection(content.recent, bookActions, showShelfHeader = showShelfHeader)
                    }
                }
                items(content.folders, key = { "folder:" + it.group.id }, contentType = { "folder" }) { entry ->
                    FolderRow(entry, folderActions, Modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()))
                }
                items(content.shown, key = { it.id }, contentType = { "book" }) { book ->
                    BookRow(book, bookActions, Modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()))
                }
            }
        }
    }
}

/** Books and folders glide to their new place when the shelf is sorted, filtered or changed. */
private fun Modifier.shelfItemMotion(scope: LazyGridItemScope, motion: MotionScheme): Modifier = with(scope) {
    animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
}

private val GRID_ROW_GAP = 20.dp

/** [AddBooksDialog] for [folder]; collects every book itself, so the library screen does not have to. */
@Composable
private fun AddBooksToFolder(
    viewModel: LibraryViewModel,
    folder: BookGroup,
    tree: FolderTree,
    onMove: (Set<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    AddBooksDialog(folder = folder, books = books.orEmpty(), tree = tree, onMove = onMove, onDismiss = onDismiss)
}

@Composable
private fun SearchTopBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Not when the field comes back with its text (after selecting): the results are what matters then.
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.library_search_close))
            }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.library_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange(""); focus.requestFocus() }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.library_search_clear))
                }
            }
        },
    )
}

/**
 * Overflow menu. Everywhere: selecting several books. In a folder: a new subfolder and the folder's own rename, move and delete;
 * everywhere but the private shelf: a new folder, Wi-Fi transfer and the private shelf; on the
 * private shelf, whether it needs the screen lock.
 */
@Composable
private fun LibraryMenu(
    onPrivateShelf: Boolean,
    folder: BookGroup?,
    onOpenWifiTransfer: () -> Unit,
    privateLocked: Boolean,
    onOpenPrivateShelf: () -> Unit,
    onSetPrivateLocked: (Boolean) -> Unit,
    onNewFolder: () -> Unit,
    folderActions: FolderActions,
    onSelect: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.library_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_select)) },
                leadingIcon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
                onClick = { open = false; onSelect() },
            )
            if (onPrivateShelf) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_private_lock)) },
                    leadingIcon = {
                        if (privateLocked) {
                            Icon(Icons.Rounded.Check, contentDescription = null)
                        } else {
                            Box(Modifier.padding(12.dp))
                        }
                    },
                    onClick = { open = false; onSetPrivateLocked(!privateLocked) },
                )
                return@DropdownMenu
            }
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (folder != null) R.string.library_folder_new_inside else R.string.library_folder_new))
                },
                leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                onClick = { open = false; onNewFolder() },
            )
            if (folder != null) {
                FolderMenuItems(folder, folderActions, onDismiss = { open = false })
                return@DropdownMenu
            }
            // Wi-Fi transfer (transfer/WifiTransferScreen.kt); also useful on an empty shelf.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.transfer_title)) },
                leadingIcon = { Icon(Icons.Rounded.Wifi, contentDescription = null) },
                onClick = { open = false; onOpenWifiTransfer() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_private_title)) },
                leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                onClick = { open = false; onOpenPrivateShelf() },
            )
        }
    }
}

/** 全部 / 书 / 文章: shown only while the library holds a web article. */
@Composable
private fun KindFilter(kind: LibraryKind, onKind: (LibraryKind) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryKind.entries.forEach { option ->
            val selected = option == kind
            FilterChip(
                selected = selected,
                onClick = { onKind(option) },
                label = {
                    Text(
                        stringResource(
                            when (option) {
                                LibraryKind.ALL -> R.string.library_kind_all
                                LibraryKind.BOOKS -> R.string.library_kind_books
                                LibraryKind.ARTICLES -> R.string.library_kind_articles
                            },
                        ),
                    )
                },
                leadingIcon = if (selected) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                } else {
                    null
                },
            )
        }
    }
}

/** Switches between the cover grid and the list. */
@Composable
private fun LayoutButton(layout: LibraryLayout, onLayout: (LibraryLayout) -> Unit) {
    if (layout == LibraryLayout.GRID) {
        IconButton(onClick = { onLayout(LibraryLayout.LIST) }) {
            Icon(Icons.AutoMirrored.Rounded.ViewList, stringResource(R.string.library_layout_list))
        }
    } else {
        IconButton(onClick = { onLayout(LibraryLayout.GRID) }) {
            Icon(Icons.Rounded.GridView, stringResource(R.string.library_layout_grid))
        }
    }
}

@Composable
private fun SortButton(sort: LibrarySort, onSort: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.library_sort))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LibrarySort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    leadingIcon = {
                        if (option == sort) {
                            Icon(Icons.Rounded.Check, contentDescription = null)
                        } else {
                            Box(Modifier.padding(12.dp))
                        }
                    },
                    onClick = {
                        open = false
                        onSort(option)
                    },
                )
            }
        }
    }
}

private val LibrarySort.label: Int
    get() = when (this) {
        LibrarySort.RECENT -> R.string.library_sort_recent
        LibrarySort.TITLE -> R.string.library_sort_title
        LibrarySort.AUTHOR -> R.string.library_sort_author
        LibrarySort.ADDED -> R.string.library_sort_added
        LibrarySort.PROGRESS -> R.string.library_sort_progress
    }

/**
 * What a book on the shelf can do. One instance serves every book (each callback takes the
 * book), so book cards and rows can skip recomposition when their book is unchanged.
 */
@Stable
private class BookActions(
    val onOpen: (Book) -> Unit,
    val onDetails: (Book) -> Unit,
    val onMove: (Book) -> Unit,
    val onToggleHidden: (Book) -> Unit,
    val onDelete: (Book) -> Unit,
    /** Starts selecting several books, with this one picked. */
    val onSelect: (Book) -> Unit,
    val onToggleSelected: (Book) -> Unit,
    private val selection: State<ShelfSelection?>,
) {
    /**
     * Whether the book is picked, or null when not selecting. Changes only for the book that was
     * toggled, so the other cards do not recompose.
     */
    @Composable
    fun selected(book: Book): Boolean? =
        remember(this, book.id) { derivedStateOf { selection.value?.contains(book.id) } }.value

    /** A tap: opens the book, or picks it while selecting. */
    fun onTap(book: Book) = if (selection.value != null) onToggleSelected(book) else onOpen(book)
}

/** Long-press menu of a book. */
@Composable
private fun BookMenu(book: Book, expanded: Boolean, onDismiss: () -> Unit, actions: BookActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_details)) },
            leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
            onClick = { onDismiss(); actions.onDetails(book) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_select)) },
            leadingIcon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
            onClick = { onDismiss(); actions.onSelect(book) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_move_to_group)) },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null) },
            onClick = { onDismiss(); actions.onMove(book) },
        )
        DropdownMenuItem(
            text = {
                Text(stringResource(if (book.hidden) R.string.library_make_public else R.string.library_make_private))
            },
            leadingIcon = {
                Icon(if (book.hidden) Icons.Rounded.LockOpen else Icons.Rounded.Lock, contentDescription = null)
            },
            onClick = { onDismiss(); actions.onToggleHidden(book) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_delete_confirm)) },
            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
            onClick = { onDismiss(); actions.onDelete(book) },
        )
    }
}

/**
 * "Recently read": a row of covers that scrolls sideways, bleeding to the screen edges past the
 * list's 16dp side padding. [showShelfHeader]: a "Shelf" heading follows, to set the row apart
 * from the folders and books below it.
 */
@Composable
private fun RecentSection(books: List<Book>, actions: BookActions, showShelfHeader: Boolean) {
    Column(Modifier.padding(bottom = if (showShelfHeader) 0.dp else 8.dp)) {
        SectionHeader(stringResource(R.string.library_recent))
        LazyRow(
            modifier = Modifier.bleed(16.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(books, key = { "recent:" + it.id }) { book ->
                BookCard(book, actions, Modifier.width(RECENT_COVER_WIDTH), compact = true)
            }
        }
        if (showShelfHeader) SectionHeader(stringResource(R.string.library_section_shelf), Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(bottom = 8.dp),
    )
}

/**
 * Widens the element by [horizontal] on each side, so it reaches past its parent's padding, and
 * lets it draw [vertical] past its top and bottom.
 */
private fun Modifier.bleed(horizontal: Dp, vertical: Dp = 0.dp): Modifier = layout { measurable, constraints ->
    val x = horizontal.roundToPx()
    val y = vertical.roundToPx()
    val placeable = measurable.measure(constraints.offset(x * 2, y * 2))
    layout(placeable.width - x * 2, placeable.height - y * 2) { placeable.place(-x, -y) }
}

/**
 * The touch area of a book or folder in the grid. Its rounded corners lie [CARD_TOUCH_MARGIN]
 * outside the content: clipping at the content's own edge cut the first letter of the last line.
 */
@Composable
internal fun Modifier.shelfCardClickable(onClick: () -> Unit, onLongClick: (() -> Unit)?, selected: Boolean? = null): Modifier = this
    .bleed(CARD_TOUCH_MARGIN, CARD_TOUCH_MARGIN)
    .clip(MaterialTheme.shapes.medium)
    .shelfItemClickable(onClick, onLongClick, selected)
    .padding(CARD_TOUCH_MARGIN)

/** The touch area of a book or folder in the list; it reaches [ROW_TOUCH_MARGIN] past the cover and the text. */
@Composable
internal fun Modifier.shelfRowClickable(onClick: () -> Unit, onLongClick: (() -> Unit)?, selected: Boolean? = null): Modifier = this
    .bleed(ROW_TOUCH_MARGIN)
    .clip(MaterialTheme.shapes.medium)
    .shelfItemClickable(onClick, onLongClick, selected)
    .padding(horizontal = ROW_TOUCH_MARGIN, vertical = 6.dp)

private val CARD_TOUCH_MARGIN = 4.dp

private val ROW_TOUCH_MARGIN = 8.dp

private val RECENT_COVER_WIDTH = 84.dp

/** The author; for a web article without one, its site (docs/feeds.md §6.5). */
private val Book.byline: String
    get() = author.ifBlank { siteName.orEmpty() }

/** [compact]: the recently read row, with a one-line title and no author. */
@Composable
private fun BookCard(book: Book, actions: BookActions, modifier: Modifier = Modifier, compact: Boolean = false) {
    var menuOpen by remember { mutableStateOf(false) }
    val selected = actions.selected(book)
    Column(
        modifier = modifier.shelfCardClickable(onClick = { actions.onTap(book) }, onLongClick = { menuOpen = true }, selected = selected),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            Cover(book, titleStyle = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium)
            BookMenu(book, menuOpen, { menuOpen = false }, actions)
            if (selected != null) SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        ShelfProgress(book.progress)
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
        )
        val byline = book.byline
        if (!compact && byline.isNotBlank()) {
            Text(
                text = byline,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * How far a book has been read, under its cover. Unread books and folders leave the space empty,
 * so the titles of a row share one line.
 */
@Composable
internal fun ShelfProgress(progress: Float) {
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (progress > 0f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                drawStopIndicator = {},
            )
        }
    }
}

/** A book in the list layout: small cover, title, author, and how far it has been read. */
@Composable
private fun BookRow(book: Book, actions: BookActions, modifier: Modifier = Modifier) {
    var menuOpen by remember { mutableStateOf(false) }
    val selected = actions.selected(book)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .shelfRowClickable(onClick = { actions.onTap(book) }, onLongClick = { menuOpen = true }, selected = selected),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(LIST_COVER_WIDTH)) {
            Cover(book, compact = true)
            BookMenu(book, menuOpen, { menuOpen = false }, actions)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val byline = book.byline
            if (byline.isNotBlank()) {
                Text(
                    byline,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (book.progress > 0f) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    LinearProgressIndicator(
                        progress = { book.progress },
                        modifier = Modifier.weight(1f),
                        drawStopIndicator = {},
                    )
                    Text(
                        "${(book.progress * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp).widthIn(min = 32.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        if (selected != null) SelectionMark(selected, Modifier.padding(start = 12.dp, end = 4.dp))
    }
}

/** [compact]: the list layout's small cover, which has no room for a text title. */
@Composable
private fun Cover(book: Book, compact: Boolean = false, titleStyle: TextStyle = MaterialTheme.typography.titleMedium) {
    val shape = if (compact) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    val modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).coverOutline(shape).clip(shape)
    if (book.coverPath != null) {
        AsyncImage(
            model = File(book.coverPath!!),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    } else {
        // Text cover for books without artwork.
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.secondaryContainer).padding(if (compact) 4.dp else 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (compact) {
                Icon(Icons.Rounded.AutoStories, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            } else {
                Text(
                    text = book.title,
                    style = titleStyle,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    textAlign = TextAlign.Center,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun ImportSummary.message(res: Resources): String = buildList {
    if (imported > 0) add(res.getQuantityString(R.plurals.library_imported, imported, imported))
    if (duplicates > 0) add(res.getQuantityString(R.plurals.library_duplicates, duplicates, duplicates))
    if (unsupported > 0) add(res.getQuantityString(R.plurals.library_unsupported, unsupported, unsupported))
    if (failed.isNotEmpty()) add(res.getString(R.string.library_failed, failed.joinToString()))
}.joinToString(" · ")

/** What the import button offers: files, or every book in a folder (docs/folder-import.md §1.1). */
@Composable
private fun ImportMenu(expanded: Boolean, onFiles: () -> Unit, onFolder: () -> Unit, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_import_files)) },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null) },
            onClick = onFiles,
        )
        DropdownMenuItem(
            text = {
                Column(Modifier.widthIn(max = 260.dp)) {
                    Text(stringResource(R.string.library_import_folder))
                    Text(
                        stringResource(R.string.library_import_folder_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            leadingIcon = { Icon(Icons.Rounded.DriveFolderUpload, contentDescription = null) },
            onClick = onFolder,
        )
    }
}
