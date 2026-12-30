package com.zenread.feature.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.data.library.BookGroupRepository
import java.io.File

/** "3 books · 1 folder" under a folder's name. */
@Composable
private fun FolderEntry.summary(): String {
    val res = LocalResources.current
    return buildList {
        add(res.getQuantityString(R.plurals.library_folder_books, books, books))
        if (folders > 0) add(res.getQuantityString(R.plurals.library_folder_subfolders, folders, folders))
    }.joinToString(" · ")
}

/** Long-press menu of a folder on the shelf. */
@Composable
private fun FolderMenu(group: BookGroup, expanded: Boolean, onDismiss: () -> Unit, actions: FolderActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        FolderMenuItems(group, actions, onDismiss)
    }
}

/** A folder's rename, move and delete: in its long-press menu, and in the overflow menu inside it. */
@Composable
internal fun FolderMenuItems(group: BookGroup, actions: FolderActions, onDismiss: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.library_folder_rename)) },
        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
        onClick = { onDismiss(); actions.onRename(group) },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.library_folder_move)) },
        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null) },
        onClick = { onDismiss(); actions.onMove(group) },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.library_folder_delete)) },
        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
        onClick = { onDismiss(); actions.onDelete(group) },
    )
}

/**
 * What a folder on the shelf can do. One instance serves every folder (each callback takes the
 * folder), so folder cards and rows can skip recomposition when their entry is unchanged.
 */
@Stable
internal class FolderActions(
    val onOpen: (BookGroup) -> Unit,
    val onRename: (BookGroup) -> Unit,
    val onMove: (BookGroup) -> Unit,
    val onDelete: (BookGroup) -> Unit,
    /** Books are being selected: folders still open, but have no long-press menu. */
    private val selection: State<ShelfSelection?>,
) {
    val selecting: Boolean by derivedStateOf { selection.value != null }
}

/** A folder in the grid: same footprint as a book cover, so the grid stays even. */
@Composable
internal fun FolderCard(entry: FolderEntry, actions: FolderActions, modifier: Modifier = Modifier) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.shelfCardClickable(
            onClick = { actions.onOpen(entry.group) },
            onLongClick = if (actions.selecting) null else ({ menuOpen = true }),
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            FolderCover(entry.covers, compact = false)
            FolderMenu(entry.group, menuOpen, { menuOpen = false }, actions)
        }
        ShelfProgress(0f)
        Text(
            text = entry.group.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = entry.summary(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A folder in the list layout. */
@Composable
internal fun FolderRow(entry: FolderEntry, actions: FolderActions, modifier: Modifier = Modifier) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .shelfRowClickable(
                onClick = { actions.onOpen(entry.group) },
                onLongClick = if (actions.selecting) null else ({ menuOpen = true }),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(LIST_COVER_WIDTH)) {
            FolderCover(entry.covers, compact = true)
            FolderMenu(entry.group, menuOpen, { menuOpen = false }, actions)
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entry.summary(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal val LIST_COVER_WIDTH = 48.dp

/**
 * A folder's cover: the covers of up to four books inside it in a 2×2 grid (most recently read
 * first), with a folder badge so it does not pass for a book. An empty folder shows a folder icon.
 * [compact]: the list layout's small cover.
 */
@Composable
private fun FolderCover(books: List<Book>, compact: Boolean) {
    val shape = if (compact) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    val gap = if (compact) 2.dp else 4.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (books.isEmpty()) {
            Icon(
                Icons.Rounded.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(if (compact) 24.dp else 56.dp),
            )
            return@Box
        }
        Column(Modifier.fillMaxSize().padding(gap * 2), verticalArrangement = Arrangement.spacedBy(gap)) {
            repeat(2) { row ->
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(2) { column ->
                        val book = books.getOrNull(row * 2 + column)
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            if (book != null) MiniCover(book, compact)
                        }
                    }
                }
            }
        }
        if (!compact) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(4.dp),
            ) {
                Icon(
                    Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** One tile of a folder cover: the book's artwork, or its initial on a tinted tile. */
@Composable
private fun MiniCover(book: Book, compact: Boolean) {
    val modifier = Modifier.fillMaxSize().clip(if (compact) RoundedCornerShape(2.dp) else MaterialTheme.shapes.extraSmall)
    val path = book.coverPath
    if (path != null) {
        AsyncImage(
            model = File(path),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            if (!compact) {
                Text(
                    book.title.trim().take(1),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

/** Where the shelf is: the library, then each folder down to the open one. Every step but the last opens. */
@Composable
internal fun FolderBreadcrumb(path: List<BookGroup>, onOpen: (String?) -> Unit, modifier: Modifier = Modifier) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "root") {
            TextButton(onClick = { onOpen(null) }) { Text(stringResource(R.string.library_shelf_top)) }
        }
        itemsIndexed(path, key = { _, g -> g.id }) { index, group ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                val last = index == path.lastIndex
                TextButton(onClick = { onOpen(group.id) }, enabled = !last) {
                    Text(
                        group.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * Picks a folder: the top level or any folder, shown as an indented tree. [current] is marked
 * (null: the top level); folders in [exclude] are left out (a folder cannot go inside itself).
 * With [onCreate], the last row names a new folder inside [createIn] and picks it.
 * [mixed]: what is being moved comes from several folders, so none is marked.
 */
@Composable
internal fun FolderPickerDialog(
    title: String,
    subtitle: String?,
    tree: FolderTree,
    current: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
    exclude: Set<String> = emptySet(),
    createIn: String? = null,
    onCreate: ((name: String) -> Unit)? = null,
    mixed: Boolean = false,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating && onCreate != null) {
        FolderNameDialog(
            title = stringResource(R.string.library_folder_new),
            initial = "",
            onConfirm = { onCreate(it) },
            onDismiss = { creating = false },
        )
        return
    }
    val currentId = current?.takeIf { tree.contains(it) }
    val rows = remember(tree, exclude) { tree.flatten().filter { (g, _) -> g.id !in exclude } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item(key = "root") {
                        FolderOption(stringResource(R.string.library_shelf_ungrouped), 0, currentId == null && !mixed, root = true) {
                            onPick(null)
                        }
                    }
                    items(rows, key = { it.first.id }) { (group, depth) ->
                        FolderOption(group.name, depth, currentId == group.id) { onPick(group.id) }
                    }
                    if (onCreate != null) {
                        item(key = "new") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { creating = true }
                                    .padding(vertical = 12.dp, horizontal = 12.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.CreateNewFolder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    stringResource(
                                        if (createIn != null) R.string.library_folder_new_inside else R.string.library_folder_new,
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 20.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
private fun FolderOption(label: String, depth: Int, selected: Boolean, root: Boolean = false, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(start = (depth * 20).dp, top = 2.dp, bottom = 2.dp),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
        Icon(
            if (root) Icons.Rounded.Home else Icons.Rounded.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Asks for a folder name (new folder or rename). */
@Composable
internal fun FolderNameDialog(
    title: String,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val valid = value.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { if (it.text.length <= BookGroupRepository.MAX_NAME_LENGTH) value = it },
                label = { Text(stringResource(R.string.library_folder_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text) }, enabled = valid) {
                Text(stringResource(R.string.library_group_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/** [parentName]: where its contents go (the library for a top-level folder). */
@Composable
internal fun DeleteFolderDialog(group: BookGroup, parentName: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
        title = { Text(stringResource(R.string.library_folder_delete_title, group.name)) },
        text = { Text(stringResource(R.string.library_folder_delete_body, parentName)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.library_folder_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/**
 * Picks several books to move into [folder]: every public book not already directly in it,
 * with where each one is now, a search field, and a confirm button that counts the choice.
 */
@Composable
internal fun AddBooksDialog(
    folder: BookGroup,
    books: List<Book>,
    tree: FolderTree,
    onMove: (Set<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // Kept as a State so each row can read just whether it is picked (see BookPickRow).
    val pickedState = rememberSaveable { mutableStateOf(emptySet<Long>()) }
    val picked by pickedState
    val candidates = remember(books, tree, folder.id) {
        books.filter { !it.hidden && tree.folderOf(it) != folder.id }
    }
    val needle = query.trim()
    val shown = remember(candidates, needle) {
        if (needle.isEmpty()) {
            candidates
        } else {
            candidates.filter { it.title.contains(needle, ignoreCase = true) || it.author.contains(needle, ignoreCase = true) }
        }
    }
    val top = stringResource(R.string.library_shelf_top)
    // "Author · Folder / Subfolder" under each title, worked out once rather than per row and frame.
    val details = remember(candidates, tree, top) {
        candidates.associate { book ->
            val where = tree.pathLabel(tree.folderOf(book)).ifEmpty { top }
            book.id to listOf(book.author, where).filter { it.isNotBlank() }.joinToString(" · ")
        }
    }
    val onToggle = remember(pickedState) {
        { id: Long, on: Boolean -> pickedState.value = if (on) pickedState.value + id else pickedState.value - id }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_folder_add_title, folder.name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (candidates.isEmpty()) {
                    Text(stringResource(R.string.library_folder_add_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    return@Column
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.library_folder_add_search)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                if (shown.isEmpty()) {
                    Text(
                        stringResource(R.string.library_folder_add_no_match),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(shown, key = { it.id }) { book ->
                        BookPickRow(book, details[book.id].orEmpty(), pickedState, onToggle)
                    }
                }
            }
        },
        confirmButton = {
            val res = LocalResources.current
            TextButton(onClick = { onMove(picked) }, enabled = picked.isNotEmpty()) {
                Text(
                    if (picked.isEmpty()) {
                        stringResource(R.string.library_folder_add_pick)
                    } else {
                        res.getQuantityString(R.plurals.library_folder_add_confirm, picked.size, picked.size)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/** One book in [AddBooksDialog]; reads only whether it is in [picked], so a toggle redraws one row. */
@Composable
private fun BookPickRow(book: Book, detail: String, picked: State<Set<Long>>, onToggle: (Long, Boolean) -> Unit) {
    val checked by remember(book.id, picked) { derivedStateOf { book.id in picked.value } }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { onToggle(book.id, it) },
            )
            .padding(vertical = 4.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
