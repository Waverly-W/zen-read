package com.zenread.feature.ttsvoices

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The switch for a voice per character, below the dialogue voice, and the cast of the book being
 * read aloud. Turning it on says what is sent where and has to be confirmed.
 */
@Composable
internal fun CastSettings(state: DialogueVoiceState, viewModel: DialogueVoiceViewModel) {
    val cast by viewModel.cast.collectAsStateWithLifecycle()
    var confirming by rememberSaveable { mutableStateOf(false) }
    var listing by rememberSaveable { mutableStateOf(false) }
    ListItem(
        onClick = { if (state.castEnabled) viewModel.setCastEnabled(false) else confirming = true },
        // It can always be turned off, also after the provider is gone.
        enabled = state.castAvailable || state.castEnabled,
        supportingContent = {
            Text(stringResource(if (state.castAvailable) R.string.tts_cast_summary else R.string.tts_cast_needs_ai))
        },
        trailingContent = {
            Switch(checked = state.castEnabled, onCheckedChange = null, enabled = state.castAvailable || state.castEnabled)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent),
    ) { Text(stringResource(R.string.tts_cast)) }
    cast?.takeIf { state.castEnabled }?.let { current ->
        if (current.failed) Note(stringResource(R.string.tts_cast_failed))
        ListItem(
            onClick = { listing = true },
            supportingContent = {
                Text(
                    current.members.joinToString(stringResource(R.string.tts_cast_separator), limit = 5) { it.member.name }
                        .ifEmpty { stringResource(R.string.tts_cast_members_empty) },
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) { Text(stringResource(R.string.tts_cast_members)) }
        if (listing) CastSheet(current, viewModel, onDismiss = { listing = false })
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.tts_cast_confirm_title)) },
            text = { Text(stringResource(R.string.tts_cast_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    viewModel.setCastEnabled(true)
                }) { Text(stringResource(R.string.tts_cast_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.tts_cast_confirm_cancel)) }
            },
        )
    }
}

/** The characters heard so far; tapping one picks their voice. */
@Composable
private fun CastSheet(cast: CastListState, viewModel: DialogueVoiceViewModel, onDismiss: () -> Unit) {
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.tts_cast_members),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        )
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 24.dp)) {
            item {
                Note(stringResource(if (cast.members.isEmpty()) R.string.tts_cast_members_empty else R.string.tts_cast_members_hint))
            }
            items(cast.members, key = { it.member.name }) { row ->
                ListItem(
                    onClick = { picking = row.member.name },
                    enabled = cast.choices.isNotEmpty(),
                    supportingContent = { Text(castVoiceLabel(cast, row)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent),
                ) { Text(row.member.name) }
            }
        }
    }
    cast.members.firstOrNull { it.member.name == picking }?.let { row ->
        RoleVoiceSheet(
            title = row.member.name,
            engine = cast.engine,
            choices = cast.choices,
            selected = row.picked?.takeIf { id -> cast.choices.any { it.id == id } },
            viewModel = viewModel,
            onSelect = { voice ->
                picking = null
                viewModel.pickForCharacter(cast, row.member.name, voice)
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun castVoiceLabel(cast: CastListState, row: CastRow): String {
    val style = row.style ?: return stringResource(R.string.tts_cast_general)
    if (cast.choices.none { it.id == style.voice }) return stringResource(R.string.tts_cast_narrator_pitch)
    val name = roleVoiceName(cast.engine, cast.choices, style.voice.orEmpty())
    return when {
        style.pitch != 1f -> stringResource(R.string.tts_cast_pitch, name)
        row.picked != null -> name
        else -> stringResource(R.string.tts_roles_auto_voice, name)
    }
}
