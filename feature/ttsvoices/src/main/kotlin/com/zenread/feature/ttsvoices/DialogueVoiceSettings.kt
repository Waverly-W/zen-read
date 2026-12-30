package com.zenread.feature.ttsvoices

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.TtsVoicePresets

/** The switch for reading dialogue in another voice, and which one; shared like [VoiceChoices]. */
@Composable
fun DialogueVoiceSettings(modifier: Modifier = Modifier, viewModel: DialogueVoiceViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    val current = state ?: return
    Column(modifier) {
        ListItem(
            onClick = { viewModel.setEnabled(!current.enabled) },
            supportingContent = { Text(stringResource(R.string.tts_roles_dialogue_summary)) },
            trailingContent = { Switch(checked = current.enabled, onCheckedChange = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) { Text(stringResource(R.string.tts_roles_dialogue)) }
        if (current.enabled) {
            if (current.choices.isEmpty()) {
                Note(stringResource(if (current.style == null) R.string.tts_roles_single_voice else R.string.tts_roles_single_voice_pitch))
            } else {
                ListItem(
                    onClick = { picking = true },
                    supportingContent = { Text(dialogueVoiceLabel(current)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                ) { Text(stringResource(R.string.tts_roles_dialogue_voice)) }
            }
            CastSettings(current, viewModel)
        }
    }
    if (picking) {
        RoleVoiceSheet(
            title = stringResource(R.string.tts_roles_dialogue_voice),
            engine = current.engine,
            choices = current.choices,
            selected = current.picked,
            viewModel = viewModel,
            onSelect = { voice ->
                picking = false
                viewModel.pick(current.engine, voice)
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun dialogueVoiceLabel(state: DialogueVoiceState): String {
    val style = state.style
    return when {
        state.picked != null -> roleVoiceName(state.engine, state.choices, state.picked)
        style == null || style.voice == state.narrator -> stringResource(R.string.tts_roles_auto_pitch)
        else -> stringResource(R.string.tts_roles_auto_voice, roleVoiceName(state.engine, state.choices, style.voice.orEmpty()))
    }
}

/** The name shown for voice [id]: the preset's when it is one, else the engine's. */
@Composable
internal fun roleVoiceName(engine: TtsEngineType, voices: List<TtsVoice>, id: String): String {
    TtsVoicePresets.online.firstOrNull { it.engine == engine && it.voice == id }?.let { return stringResource(presetText(it).first) }
    val voice = voices.firstOrNull { it.id == id } ?: return id
    // System voices are all named after their language; only the id tells them apart.
    return if (engine == TtsEngineType.SYSTEM) voice.id else voice.name.ifBlank { voice.id }
}

/** Picks a role's voice among [choices]; the first row leaves it to the app. */
@Composable
internal fun RoleVoiceSheet(
    title: String,
    engine: TtsEngineType,
    choices: List<TtsVoice>,
    selected: String?,
    viewModel: DialogueVoiceViewModel,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val previewing by viewModel.previewing.collectAsStateWithLifecycle()
    val sample = stringResource(R.string.tts_roles_sample)
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 24.dp)) {
            item {
                RoleVoiceRow(
                    name = stringResource(R.string.tts_roles_auto),
                    detail = null,
                    selected = selected == null,
                    onSelect = { onSelect(null) },
                )
            }
            items(choices, key = { it.id }) { voice ->
                RoleVoiceRow(
                    name = roleVoiceName(engine, choices, voice.id),
                    detail = voiceDetail(voice),
                    selected = voice.id == selected,
                    onSelect = { onSelect(voice.id) },
                    previewing = previewing == voice.id,
                    onPreview = { viewModel.preview(engine, voice.id, sample) },
                )
            }
        }
    }
}

@Composable
private fun RoleVoiceRow(
    name: String,
    detail: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    previewing: Boolean = false,
    onPreview: (() -> Unit)? = null,
) {
    ListItem(
        selected = selected,
        onClick = onSelect,
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onPreview != null) {
                    IconButton(onClick = onPreview) {
                        if (previewing) {
                            Icon(Icons.Rounded.Stop, stringResource(R.string.tts_voices_preview_stop))
                        } else {
                            Icon(Icons.Rounded.PlayArrow, stringResource(R.string.tts_voices_preview))
                        }
                    }
                }
                if (selected) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = stringResource(R.string.tts_voices_selected),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) { Text(name) }
}

@Composable
private fun voiceDetail(voice: TtsVoice): String? = listOfNotNull(
    when (voice.gender) {
        "Female" -> stringResource(R.string.tts_roles_female)
        "Male" -> stringResource(R.string.tts_roles_male)
        else -> null
    },
    voice.locale.takeIf { it.isNotBlank() },
    stringResource(R.string.tts_roles_needs_network).takeIf { voice.requiresNetwork },
).joinToString(" · ").ifEmpty { null }
