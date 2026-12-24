package com.zenread.feature.library

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.zenread.core.designsystem.component.floatingBottomPadding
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
    val closeSearch = {
        searching = false
        viewModel.setQuery("")
    }
    BackHandler(enabled = searching) { closeSearch() }
    BackHandler(enabled = onPrivateShelf && !searching) { viewModel.closePrivateShelf() }
    BackHandler(enabled = folder != null && !onPrivateShelf && !searching) { viewModel.goUp() }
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
    val folderActions = remember(viewModel) {
        FolderActions(
            onOpen = { group -> viewModel.openFolder(group.id) },
            onRename = { group -> renaming = group },
            onMove = { group -> movingFolder = group },
            onDelete = { group -> deletingFolder = group },
        )
    }
    val openBook by rememberUpdatedState(onOpenBook)
    val openDetails by rememberUpdatedState(onOpenDetails)
    val bookActions = remember(viewModel) {
        BookActions(
            onOpen = { book -> openBook(book.id) },
            onDetails = { book -> openDetails(book.id) },
            onMove = { book -> moving = book },
            onToggleHidden = { book -> viewModel.setHidden(book, !book.hidden) },
            onDelete = { book -> pendingDelete = book },
        )
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            Column {
                if (searching) {
                    SearchTopBar(query = query, onQueryChange = viewModel::setQuery, onClose = closeSearch)
                } else {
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
                            )
                        },
                        scrollBehavior = scrollBehavior,
                    )
                }
                if (path.isNotEmpty() && !onPrivateShelf) {
                    FolderBreadcrumb(path = path, onOpen = viewModel::openFolder)
                }
                if (hasArticles) KindFilter(kind = kind, onKind = viewModel::setKind)
                folderImport?.let { progress ->
                    FolderImportCard(progress, onCancel = viewModel::cancelFolderImport)
                } ?: run {
                    if (importing) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        floatingActionButton = {
            Box {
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
        val shelfContent = content
        val list = shelfContent?.shown
        val folders = shelfContent?.folders.orEmpty()
        when {
            shelfContent == null || list == null ->
                Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            !shelfContent.hasBooks && folders.isEmpty() -> EmptyState(
                icon = Icons.Rounded.AutoStories,
                title = stringResource(R.string.library_empty_title),
                body = stringResource(R.string.library_empty_body),
                modifier = Modifier.padding(padding),
            )
            list.isEmpty() && query.isBlank() && onPrivateShelf -> EmptyState(
                icon = Icons.Rounded.Lock,
                title = stringResource(R.string.library_private_empty_title),
                body = stringResource(R.string.library_private_empty_body),
                modifier = Modifier.padding(padding),
            )
            list.isEmpty() && folders.isEmpty() && query.isBlank() -> EmptyState(
                icon = Icons.Rounded.FolderOpen,
                title = stringResource(R.string.library_shelf_empty_title),
                body = stringResource(R.string.library_shelf_empty_body),
                modifier = Modifier.padding(padding),
                action = if (folder != null && shelfContent.hasBooks) {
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
            list.isEmpty() && folders.isEmpty() -> EmptyState(
                icon = Icons.Rounded.SearchOff,
                title = stringResource(R.string.library_search_empty_title),
                body = stringResource(R.string.library_search_empty_body, query.trim()),
                modifier = Modifier.padding(padding),
            )
            else -> {
                val contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + floatingBottomPadding(own = 96.dp),
                )
                // Recently read, from every folder: only on the top level, and not while searching.
                val recent = shelfContent.recent
                val showRecent = shelf == ShelfFilter.Root && !searching && query.isBlank() && recent.isNotEmpty()
                val hasShelfItems = list.isNotEmpty() || folders.isNotEmpty()
                val recentSection: @Composable () -> Unit = {
                    RecentSection(recent, bookActions, showShelfHeader = hasShelfItems)
                }
                when (layout) {
                    LibraryLayout.GRID -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 108.dp),
                        contentPadding = contentPadding,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        if (showRecent) {
                            item(key = "recent", span = { GridItemSpan(maxLineSpan) }, contentType = "recent") { recentSection() }
                        }
                        items(folders, key = { "folder:" + it.group.id }, contentType = { "folder" }) { entry ->
                            FolderCard(entry, folderActions)
                        }
                        items(list, key = { it.id }, contentType = { "book" }) { book -> BookCard(book, bookActions) }
                    }
                    LibraryLayout.LIST -> LazyColumn(
                        contentPadding = contentPadding,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (showRecent) item(key = "recent", contentType = "recent") { recentSection() }
                        items(folders, key = { "folder:" + it.group.id }, contentType = { "folder" }) { entry ->
                            FolderRow(entry, folderActions)
                        }
                        items(list, key = { it.id }, contentType = { "book" }) { book -> BookRow(book, bookActions) }
                    }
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
                    Text(stringResource(R.string.library_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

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
    LaunchedEffect(Unit) { focus.requestFocus() }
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
 * Overflow menu. In a folder: a new subfolder and the folder's own rename, move and delete;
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
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.library_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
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

/** Switches between the cover grid and the list. */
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
)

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
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.shelfCardClickable(onClick: () -> Unit, onLongClick: () -> Unit): Modifier = this
    .bleed(CARD_TOUCH_MARGIN, CARD_TOUCH_MARGIN)
    .clip(MaterialTheme.shapes.medium)
    .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    .padding(CARD_TOUCH_MARGIN)

private val CARD_TOUCH_MARGIN = 4.dp

private val RECENT_COVER_WIDTH = 84.dp

/** The author; for a web article without one, its site (docs/feeds.md §6.5). */
private val Book.byline: String
    get() = author.ifBlank { siteName.orEmpty() }

/** [compact]: the recently read row, with a one-line title and no author. */
@Composable
private fun BookCard(book: Book, actions: BookActions, modifier: Modifier = Modifier, compact: Boolean = false) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.shelfCardClickable(onClick = { actions.onOpen(book) }, onLongClick = { menuOpen = true }),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            Cover(book)
            BookMenu(book, menuOpen, { menuOpen = false }, actions)
        }
        if (book.progress > 0f) {
            LinearProgressIndicator(
                progress = { book.progress },
                modifier = Modifier.fillMaxWidth(),
                drawStopIndicator = {},
            )
        }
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

/** A book in the list layout: small cover, title, author, and how far it has been read. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(book: Book, actions: BookActions) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = { actions.onOpen(book) }, onLongClick = { menuOpen = true })
            .padding(vertical = 6.dp),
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
    }
}

/** [compact]: the list layout's small cover, which has no room for a text title. */
@Composable
private fun Cover(book: Book, compact: Boolean = false) {
    val shape = if (compact) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    val modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape)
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
            modifier = modifier.background(MaterialTheme.colorScheme.secondaryContainer).padding(if (compact) 4.dp else 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (compact) {
                Icon(Icons.Rounded.AutoStories, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            } else {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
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
