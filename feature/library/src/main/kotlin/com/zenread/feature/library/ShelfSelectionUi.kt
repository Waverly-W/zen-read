package com.zenread.feature.library

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.designsystem.motion.rememberLastNonNull
import com.zenread.core.model.Book

private enum class ShelfBar { TITLE, SEARCH, SELECTION }

/** The library's top bar: its title, the search field, or, over either, the selection. */
@Composable
internal fun ShelfTopBar(
    searching: Boolean,
    selecting: Boolean,
    selectionBar: @Composable () -> Unit,
    searchBar: @Composable () -> Unit,
    titleBar: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = when {
            selecting -> ShelfBar.SELECTION
            searching -> ShelfBar.SEARCH
            else -> ShelfBar.TITLE
        },
        transitionSpec = { ZenMotion.switchBars(motion) },
        label = "top-bar",
    ) { bar ->
        when (bar) {
            ShelfBar.TITLE -> titleBar()
            ShelfBar.SEARCH -> searchBar()
            ShelfBar.SELECTION -> selectionBar()
        }
    }
}

/** Close, how many books are picked, and 全选 / 取消全选 for the books on screen ([shown]). */
@Composable
internal fun SelectionTopBar(
    selection: State<ShelfSelection?>,
    shown: List<Book>,
    onToggleAll: () -> Unit,
    onClose: () -> Unit,
) {
    // Kept while the bar fades out.
    val picked = rememberLastNonNull(selection.value) ?: return
    val res = LocalResources.current
    val all = remember(picked, shown) { picked.hasAll(shown) }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, stringResource(R.string.library_select_close))
            }
        },
        title = {
            Text(
                res.getQuantityString(R.plurals.library_selected, picked.ids.size, picked.ids.size),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        },
        actions = {
            TextButton(onClick = onToggleAll, enabled = shown.isNotEmpty()) {
                Text(stringResource(if (all) R.string.library_select_none else R.string.library_select_all))
            }
        },
    )
}

/** What can be done with the picked books; above the navigation bar, only while selecting. */
@Composable
internal fun SelectionBottomBar(
    selection: State<ShelfSelection?>,
    onMove: () -> Unit,
    onSetHidden: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val current = selection.value
    AnimatedVisibility(current != null, enter = ZenMotion.enterFromBottom, exit = ZenMotion.exitToBottom) {
        val picked = rememberLastNonNull(current) ?: return@AnimatedVisibility
        // Leaving, the bar no longer takes taps.
        val enabled = current != null && picked.ids.isNotEmpty()
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(BottomAppBarDefaults.windowInsets),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val item = Modifier.weight(1f)
                SelectionAction(Icons.AutoMirrored.Rounded.DriveFileMove, R.string.library_move_to_group, enabled, onMove, item)
                if (picked.privateShelf) {
                    SelectionAction(Icons.Rounded.LockOpen, R.string.library_make_public, enabled, { onSetHidden(false) }, item)
                } else {
                    SelectionAction(Icons.Rounded.Lock, R.string.library_make_private, enabled, { onSetHidden(true) }, item)
                }
                SelectionAction(Icons.Rounded.Delete, R.string.library_delete_confirm, enabled, onDelete, item)
            }
        }
    }
}

@Composable
private fun SelectionAction(
    icon: ImageVector,
    @StringRes label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
    Column(
        modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The corner mark of a book while selecting: a check mark when picked, an empty ring when not. */
@Composable
internal fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (selected) colors.primary else colors.surface.copy(alpha = 0.8f))
            .border(2.dp, if (selected) colors.onPrimary else colors.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // The card itself says "checked" to screen readers.
        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(16.dp))
    }
}

/**
 * A tap and, unless null, a long press; while selecting ([selected] is not null) a checkbox with
 * no long press, tinted when it is picked.
 */
@Composable
internal fun Modifier.shelfItemClickable(onClick: () -> Unit, onLongClick: (() -> Unit)?, selected: Boolean?): Modifier =
    if (selected == null) {
        combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        (if (selected) background(MaterialTheme.colorScheme.secondaryContainer) else this)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
    }

internal enum class SelectionDialog { MOVE, DELETE }

/** The folder picker and the delete confirmation for the picked books, and the message after each action. */
@Composable
internal fun SelectionDialogs(
    dialog: SelectionDialog?,
    viewModel: LibraryViewModel,
    snackbar: SnackbarHostState,
    tree: FolderTree,
    /** The folder on screen, where a new folder goes. */
    here: String?,
    onDismiss: () -> Unit,
) {
    val resources = LocalResources.current
    LaunchedEffect(viewModel, resources) {
        viewModel.bulkResults.collect { snackbar.showSnackbar(it.message(resources)) }
    }
    if (dialog == null) return
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val books by viewModel.books.collectAsStateWithLifecycle()
    val picked = selection
    val count = picked?.ids?.size ?: 0
    // Also when sync deleted the last picked book, or the process was restored without a selection.
    if (picked == null || count == 0) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    when (dialog) {
        SelectionDialog.MOVE -> {
            val folders = remember(picked, books, tree) {
                books.orEmpty().filter { it.id in picked }.mapTo(HashSet()) { tree.folderOf(it) }
            }
            FolderPickerDialog(
                title = stringResource(R.string.library_move_title),
                subtitle = resources.getQuantityString(R.plurals.library_selected, count, count),
                tree = tree,
                current = folders.singleOrNull(),
                mixed = folders.size != 1,
                onPick = { folderId ->
                    viewModel.moveSelected(folderId)
                    onDismiss()
                },
                createIn = here,
                onCreate = { name ->
                    viewModel.moveSelectedToNewFolder(name, here)
                    onDismiss()
                },
                onDismiss = onDismiss,
            )
        }
        SelectionDialog.DELETE -> {
            val content by viewModel.content.collectAsStateWithLifecycle()
            // Picked in another folder: say so, since those books cannot be seen behind the dialog.
            val elsewhere = remember(picked, content) { count - content?.shown.orEmpty().count { it.id in picked } }
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                title = { Text(resources.getQuantityString(R.plurals.library_delete_many_title, count, count)) },
                text = {
                    Column {
                        Text(stringResource(R.string.library_delete_many_body))
                        if (elsewhere > 0) {
                            Text(
                                resources.getQuantityString(R.plurals.library_delete_many_elsewhere, elsewhere, elsewhere),
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.deleteSelected(); onDismiss() }) {
                        Text(stringResource(R.string.library_delete_confirm), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        }
    }
}

private fun BulkResult.message(res: Resources): String {
    val count = books ?: return res.getString(R.string.library_bulk_failed)
    val text = when (action) {
        BulkAction.MOVE -> R.plurals.library_bulk_moved
        BulkAction.MAKE_PRIVATE -> R.plurals.library_bulk_made_private
        BulkAction.MAKE_PUBLIC -> R.plurals.library_bulk_made_public
        BulkAction.DELETE -> R.plurals.library_bulk_deleted
    }
    return res.getQuantityString(text, count, count)
}
