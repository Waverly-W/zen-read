package com.zenread.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.model.BookGroup
import com.zenread.data.library.BookGroupRepository

/**
 * One chip per shelf: everything, each group, and the books in no group. With a group chosen, a
 * menu next to the chips renames or deletes it.
 */
@Composable
internal fun ShelfChips(
    groups: List<BookGroup>,
    shelf: ShelfFilter,
    onSelect: (ShelfFilter) -> Unit,
    onRename: (BookGroup) -> Unit,
    onDelete: (BookGroup) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "all") {
                FilterChip(
                    selected = shelf == ShelfFilter.All,
                    onClick = { onSelect(ShelfFilter.All) },
                    label = { Text(stringResource(R.string.library_shelf_all)) },
                )
            }
            items(groups, key = { it.id }) { group ->
                FilterChip(
                    selected = shelf == ShelfFilter.Group(group.id),
                    onClick = { onSelect(ShelfFilter.Group(group.id)) },
                    label = { Text(group.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
            item(key = "ungrouped") {
                FilterChip(
                    selected = shelf == ShelfFilter.Ungrouped,
                    onClick = { onSelect(ShelfFilter.Ungrouped) },
                    label = { Text(stringResource(R.string.library_shelf_ungrouped)) },
                )
            }
        }
        val selected = (shelf as? ShelfFilter.Group)?.let { s -> groups.firstOrNull { it.id == s.id } }
        if (selected != null) {
            var open by remember { mutableStateOf(false) }
            Box(Modifier.padding(end = 4.dp)) {
                IconButton(onClick = { open = true }) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.library_group_options, selected.name))
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_group_rename)) },
                        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                        onClick = { open = false; onRename(selected) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_group_delete)) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                        onClick = { open = false; onDelete(selected) },
                    )
                }
            }
        }
    }
}

/**
 * Picks the group for a book: an existing one, none, or a new one named on the spot.
 * [current] is the book's group id (null: none).
 */
@Composable
internal fun MoveToGroupDialog(
    title: String,
    groups: List<BookGroup>,
    current: String?,
    onMove: (String?) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating) {
        GroupNameDialog(
            title = stringResource(R.string.library_group_new),
            initial = "",
            onConfirm = { onCreate(it) },
            onDismiss = { creating = false },
        )
        return
    }
    val currentId = current?.takeIf { id -> groups.any { it.id == id } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_move_title)) },
        text = {
            Column {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    item(key = "none") {
                        GroupOption(stringResource(R.string.library_shelf_ungrouped), currentId == null) { onMove(null) }
                    }
                    items(groups, key = { it.id }) { group ->
                        GroupOption(group.name, currentId == group.id) { onMove(group.id) }
                    }
                    item(key = "new") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { creating = true }
                                .padding(vertical = 12.dp, horizontal = 12.dp),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                stringResource(R.string.library_group_new),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 20.dp),
                            )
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
private fun GroupOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 4.dp),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Asks for a group name (new group or rename). */
@Composable
internal fun GroupNameDialog(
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
                label = { Text(stringResource(R.string.library_group_name)) },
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

@Composable
internal fun DeleteGroupDialog(group: BookGroup, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
        title = { Text(stringResource(R.string.library_group_delete_title, group.name)) },
        text = { Text(stringResource(R.string.library_group_delete_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.library_group_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
