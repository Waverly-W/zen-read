package com.zenread.feature.ttsvoices

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.data.tts.TtsVoicePreset
import com.zenread.data.tts.TtsVoicePresets
import com.zenread.data.tts.offline.PackState

/**
 * The voices to pick from, online first. One tap chooses a voice (downloading an offline one
 * first); with [showPreview] each row also has a play button. Not lazy: it is a few rows, placed
 * inside the caller's list or sheet.
 */
@Composable
fun VoiceChoices(
    showPreview: Boolean,
    modifier: Modifier = Modifier,
    viewModel: VoiceChoiceViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val packs by viewModel.packs.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val previewing by viewModel.previewing.collectAsStateWithLifecycle()
    val current = settings ?: return
    val selected = TtsVoicePresets.selected(current)
    val sample = stringResource(R.string.tts_voices_sample)
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }

    Column(modifier) {
        if (selected == null) Note(stringResource(R.string.tts_voices_custom))
        Section(stringResource(R.string.tts_voices_online), stringResource(R.string.tts_voices_online_summary))
        TtsVoicePresets.online.forEach { preset ->
            VoiceRow(
                preset = preset,
                selected = preset == selected,
                pack = null,
                pending = false,
                previewing = previewing == preset.key,
                showPreview = showPreview,
                onChoose = { viewModel.choose(preset) },
                onPreview = { viewModel.preview(preset, sample) },
                onCancel = {},
            )
        }
        Section(stringResource(R.string.tts_voices_local), stringResource(R.string.tts_voices_local_summary))
        TtsVoicePresets.local.forEach { preset ->
            VoiceRow(
                preset = preset,
                selected = preset == selected,
                pack = preset.pack?.let { packs[it.id] ?: PackState.NotInstalled },
                pending = pending == preset.key,
                previewing = previewing == preset.key,
                showPreview = showPreview,
                onChoose = { viewModel.choose(preset) },
                onPreview = { viewModel.preview(preset, sample) },
                onCancel = { viewModel.cancelDownload(preset) },
            )
        }
    }
}

/** [VoiceChoices] in a bottom sheet, for the reader's read-aloud bar. Choosing applies at once. */
@Composable
fun VoiceChoiceSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Text(
                stringResource(R.string.tts_voices_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            DialogueVoiceSettings(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp))
            VoiceChoices(showPreview = false, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun Section(title: String, summary: String) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun VoiceRow(
    preset: TtsVoicePreset,
    selected: Boolean,
    /** Download state of an offline voice's pack; null for voices that need none. */
    pack: PackState?,
    pending: Boolean,
    previewing: Boolean,
    showPreview: Boolean,
    onChoose: () -> Unit,
    onPreview: () -> Unit,
    onCancel: () -> Unit,
) {
    val (name, description) = presetText(preset)
    val available = pack == null || pack == PackState.Installed
    ListItem(
        selected = selected,
        onClick = onChoose,
        supportingContent = {
            Column {
                Text(stringResource(description))
                when {
                    pack is PackState.Downloading -> {
                        Text(
                            stringResource(
                                if (pack.imported) R.string.tts_voices_importing else R.string.tts_voices_downloading,
                                (pack.fraction * 100).toInt(),
                            ),
                        )
                        LinearProgressIndicator(progress = { pack.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    pack is PackState.Failed -> Text(stringResource(R.string.tts_voices_download_failed), color = MaterialTheme.colorScheme.error)
                    !available -> Text(stringResource(R.string.tts_voices_download_size, downloadSize(preset)))
                }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    pack is PackState.Downloading -> IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.tts_voices_cancel))
                    }
                    !available -> Icon(Icons.Rounded.Download, stringResource(R.string.tts_voices_download))
                    showPreview -> IconButton(onClick = onPreview) {
                        if (previewing) {
                            Icon(Icons.Rounded.Stop, stringResource(R.string.tts_voices_preview_stop))
                        } else {
                            Icon(Icons.Rounded.PlayArrow, stringResource(R.string.tts_voices_preview))
                        }
                    }
                }
                if (selected || pending) {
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
    ) { Text(stringResource(name)) }
}

@Composable
private fun downloadSize(preset: TtsVoicePreset): String =
    Formatter.formatShortFileSize(LocalContext.current, preset.pack?.downloadBytes ?: 0)

/** Name and description (string resources) of a preset. */
internal fun presetText(preset: TtsVoicePreset): Pair<Int, Int> = when (preset.key) {
    TtsVoicePresets.XIAOXIAO.key -> R.string.tts_voice_xiaoxiao to R.string.tts_voice_xiaoxiao_summary
    TtsVoicePresets.YUNXI.key -> R.string.tts_voice_yunxi to R.string.tts_voice_yunxi_summary
    TtsVoicePresets.XIAOYI.key -> R.string.tts_voice_xiaoyi to R.string.tts_voice_xiaoyi_summary
    TtsVoicePresets.YUNYANG.key -> R.string.tts_voice_yunyang to R.string.tts_voice_yunyang_summary
    TtsVoicePresets.YUNJIAN.key -> R.string.tts_voice_yunjian to R.string.tts_voice_yunjian_summary
    TtsVoicePresets.YUNXIA.key -> R.string.tts_voice_yunxia to R.string.tts_voice_yunxia_summary
    TtsVoicePresets.XIAOYA.key -> R.string.tts_voice_xiaoya to R.string.tts_voice_xiaoya_summary
    TtsVoicePresets.KOKORO_FEMALE.key -> R.string.tts_voice_kokoro_female to R.string.tts_voice_kokoro_summary
    TtsVoicePresets.KOKORO_MALE.key -> R.string.tts_voice_kokoro_male to R.string.tts_voice_kokoro_summary
    else -> R.string.tts_voice_system to R.string.tts_voice_system_summary
}
