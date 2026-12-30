package com.zenread.feature.settings.tts

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.draw.clip
import com.zenread.feature.ttsvoices.DialogueVoiceSettings
import com.zenread.feature.ttsvoices.VoiceChoices
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.data.tts.OpenAiTtsRequest
import com.zenread.data.tts.SleepTimerOption
import com.zenread.data.tts.SystemTtsEngineInfo
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsVoice
import com.zenread.data.tts.offline.OfflineVoicePack
import com.zenread.data.tts.offline.OfflineVoicePacks
import com.zenread.data.tts.offline.PackState
import com.zenread.feature.settings.R
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.layout.size

/** Settings › Read aloud: engine, voice, speed, pitch, OpenAI-compatible service, sleep timer. */
@Composable
fun TtsSettingsScreen(onBack: () -> Unit, viewModel: TtsSettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val voices by viewModel.voices.collectAsStateWithLifecycle()
    val hasKey by viewModel.hasKey.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val offlinePacks by viewModel.offlinePacks.collectAsStateWithLifecycle()
    val systemEngines by viewModel.systemEngines.collectAsStateWithLifecycle()
    var pickingVoice by rememberSaveable { mutableStateOf(false) }
    var pickingEngine by rememberSaveable { mutableStateOf(false) }
    val replaceRules by viewModel.replaceRules.collectAsStateWithLifecycle()
    val builtInStates by viewModel.builtInRuleStates.collectAsStateWithLifecycle()
    var rulesOpen by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }

    if (rulesOpen) {
        BackHandler { rulesOpen = false }
        TtsReplaceRulesScreen(
            rules = replaceRules,
            builtInStates = builtInStates,
            onToggleBuiltIn = viewModel::setBuiltInRule,
            onSave = viewModel::saveRule,
            onDelete = { viewModel.deleteRule(it.id) },
            onRestore = viewModel::restoreRule,
            onMove = { rule, delta -> viewModel.moveRule(rule.id, delta) },
            onBack = { rulesOpen = false },
        )
        return
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_tts)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val current = settings ?: return@Scaffold
        // In auto mode the voice and speech options are Edge's, the engine auto mode leads with.
        val view = if (current.autoEngine) current.copy(engine = current.primaryEngine) else current
        LaunchedEffect(view.engine, view.systemEngine) { viewModel.loadVoices(view.engine, view.systemEngine) }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Group(stringResource(R.string.tts_settings_voices)) {
                    VoiceChoices(showPreview = true)
                    ListItem(
                        onClick = { viewModel.updateVoice { it.copy(matchBookLanguage = !current.matchBookLanguage) } },
                        supportingContent = { Text(stringResource(R.string.tts_settings_match_language_summary)) },
                        trailingContent = { Switch(checked = current.matchBookLanguage, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) { Text(stringResource(R.string.tts_settings_match_language)) }
                }
            }
            item {
                Group(stringResource(R.string.tts_roles_group)) { DialogueVoiceSettings() }
            }
            item {
                Group(stringResource(R.string.tts_settings_speech)) {
                    ValueSlider(
                        label = stringResource(R.string.tts_settings_rate),
                        value = current.rate,
                        range = TtsSettings.RATE_RANGE,
                        steps = 24,
                        onChange = { rate -> viewModel.update { it.copy(rate = rate) } },
                    )
                    val pitchSupported = TtsSettings.supportsPitch(view.engine, current.openAiModel)
                    ValueSlider(
                        label = stringResource(R.string.tts_settings_pitch),
                        value = current.pitch,
                        range = TtsSettings.PITCH_RANGE,
                        steps = 14,
                        enabled = pitchSupported,
                        onChange = { pitch -> viewModel.update { it.copy(pitch = pitch) } },
                    )
                    if (!pitchSupported) {
                        Hint(
                            stringResource(
                                if (view.engine == TtsEngineType.OFFLINE) {
                                    R.string.tts_settings_pitch_unsupported_offline
                                } else {
                                    R.string.tts_settings_pitch_unsupported
                                },
                            ),
                        )
                    }
                }
            }
            item {
                Group(stringResource(R.string.tts_rules_group)) {
                    ReplaceRulesEntry(replaceRules, builtInStates) { rulesOpen = true }
                }
            }
            item {
                Group(stringResource(R.string.tts_settings_sleep_timer)) {
                    Hint(stringResource(R.string.tts_settings_sleep_timer_summary))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        SleepTimerOption.choices.forEach { minutes ->
                            FilterChip(
                                selected = current.sleepTimerMinutes == minutes,
                                onClick = { viewModel.update { it.copy(sleepTimerMinutes = minutes) } },
                                label = { Text(sleepChoiceLabel(minutes)) },
                            )
                        }
                    }
                }
            }
            item {
                AdvancedToggle(expanded = advancedOpen, onToggle = { advancedOpen = !advancedOpen })
            }
            if (advancedOpen) {
            item {
                Group(stringResource(R.string.tts_settings_engine)) {
                    ListItem(
                        onClick = { viewModel.updateVoice { it.copy(autoEngine = !current.autoEngine) } },
                        supportingContent = { Text(stringResource(R.string.tts_settings_auto_summary)) },
                        trailingContent = { Switch(checked = current.autoEngine, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) { Text(stringResource(R.string.tts_settings_auto)) }
                    if (!current.autoEngine) ManualEngine(current, systemEngines, viewModel) {
                        viewModel.loadSystemEngines()
                        pickingEngine = true
                    }
                }
            }
            item {
                Group(stringResource(R.string.tts_settings_offline_packs)) {
                    if (current.autoEngine) Hint(stringResource(R.string.tts_settings_offline_auto_hint))
                    OfflinePacks(
                        states = offlinePacks,
                        onDownload = viewModel::downloadPack,
                        onCancel = viewModel::cancelPack,
                        onDelete = viewModel::deletePack,
                        onImport = viewModel::importPack,
                    )
                }
            }
            item {
                Group(stringResource(R.string.tts_settings_voice_all)) {
                    ListItem(
                        onClick = {
                            viewModel.loadVoices(view.engine, view.systemEngine)
                            pickingVoice = true
                        },
                        supportingContent = { Text(stringResource(R.string.tts_settings_voice_change)) },
                        leadingContent = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) { Text(voiceLabel(view, voices.voices, offlinePacks)) }
                    PreviewButton(
                        playing = preview == PreviewState.PLAYING,
                        failed = preview == PreviewState.FAILED,
                        onPreview = viewModel::preview,
                        onStop = viewModel::stopPreview,
                    )
                }
            }
            if (view.engine == TtsEngineType.OPENAI) {
                item {
                    Group(stringResource(R.string.tts_settings_openai)) {
                        OpenAiFields(
                            settings = current,
                            hasKey = hasKey,
                            onUpdate = viewModel::update,
                            onSaveKey = viewModel::saveKey,
                            onClearKey = viewModel::clearKey,
                        )
                    }
                }
            }
            }
        }

        if (pickingVoice) {
            VoicePickerSheet(
                engine = view.engine,
                systemEngine = view.systemEngine,
                selected = view.voice,
                state = voices,
                onRetry = { viewModel.loadVoices(view.engine, view.systemEngine, force = true) },
                onSelect = { id ->
                    pickingVoice = false
                    val target = view.engine
                    viewModel.updateVoice {
                        when (target) {
                            TtsEngineType.SYSTEM -> it.copy(systemVoice = id)
                            TtsEngineType.OFFLINE -> it.copy(offlineVoice = id)
                            TtsEngineType.EDGE -> it.copy(edgeVoice = id ?: TtsSettings.DEFAULT_EDGE_VOICE)
                            TtsEngineType.OPENAI -> it.copy(openAiVoice = id ?: TtsSettings.DEFAULT_OPENAI_VOICE)
                        }
                    }
                },
                onDismiss = { pickingVoice = false },
            )
        }
        if (pickingEngine) {
            SystemEnginePickerSheet(
                selected = current.systemEngine,
                state = systemEngines,
                onSelect = { packageName ->
                    pickingEngine = false
                    viewModel.selectSystemEngine(packageName)
                },
                onDismiss = { pickingEngine = false },
            )
        }
    }
}

/** Shows or hides the engine options; most readers only need the voice list. */
@Composable
private fun AdvancedToggle(expanded: Boolean, onToggle: () -> Unit) {
    ListItem(
        onClick = onToggle,
        supportingContent = { Text(stringResource(R.string.tts_settings_advanced_summary)) },
        trailingContent = {
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.clip(MaterialTheme.shapes.extraLarge),
    ) { Text(stringResource(R.string.tts_settings_advanced)) }
}

/** The engine chosen by hand, when auto mode is off. */
@Composable
private fun ManualEngine(
    current: TtsSettings,
    systemEngines: SystemEnginesState,
    viewModel: TtsSettingsViewModel,
    onPickSystemEngine: () -> Unit,
) {
    EngineSelector(current.engine) { engine -> viewModel.updateVoice { it.copy(engine = engine) } }
    Text(
        text = stringResource(
            when (current.engine) {
                TtsEngineType.SYSTEM -> R.string.tts_settings_engine_system_summary
                TtsEngineType.OFFLINE -> R.string.tts_settings_engine_offline_summary
                TtsEngineType.EDGE -> R.string.tts_settings_engine_edge_summary
                TtsEngineType.OPENAI -> R.string.tts_settings_engine_openai_summary
            },
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    if (current.engine == TtsEngineType.SYSTEM) {
        SystemEngineRow(selected = current.systemEngine, state = systemEngines, onClick = onPickSystemEngine)
        SystemTtsSettingsLink()
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun EngineSelector(selected: TtsEngineType, onSelect: (TtsEngineType) -> Unit) {
    val engines = TtsEngineType.entries
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        engines.forEachIndexed { index, engine ->
            SegmentedButton(
                selected = engine == selected,
                onClick = { onSelect(engine) },
                shape = SegmentedButtonDefaults.itemShape(index, engines.size),
                label = { Text(engineLabel(engine), maxLines = 1) },
            )
        }
    }
}

@Composable
internal fun engineLabel(engine: TtsEngineType): String = stringResource(
    when (engine) {
        TtsEngineType.SYSTEM -> R.string.tts_settings_engine_system
        TtsEngineType.OFFLINE -> R.string.tts_settings_engine_offline
        TtsEngineType.EDGE -> R.string.tts_settings_engine_edge
        TtsEngineType.OPENAI -> R.string.tts_settings_engine_openai
    },
)

/** Which installed engine reads aloud: the system setting, or one picked here. */
@Composable
private fun SystemEngineRow(selected: String?, state: SystemEnginesState, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        supportingContent = { Text(systemEngineLabel(selected, state)) },
        leadingContent = { Icon(Icons.Rounded.GraphicEq, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { Text(stringResource(R.string.tts_settings_system_engine)) }
}

@Composable
private fun systemEngineLabel(selected: String?, state: SystemEnginesState): String {
    fun labelOf(packageName: String) = state.engines.firstOrNull { it.packageName == packageName }?.label
    if (selected == null) {
        val current = state.defaultPackage?.let { labelOf(it) ?: it }
        return if (current == null) {
            stringResource(R.string.tts_settings_system_engine_follow)
        } else {
            stringResource(R.string.tts_settings_system_engine_follow_current, current)
        }
    }
    val label = labelOf(selected)
    return when {
        label != null -> label
        // Before the list arrives, don't flash "not installed".
        !state.loaded -> selected
        else -> stringResource(R.string.tts_settings_system_engine_missing, selected)
    }
}

@Composable
private fun SystemEnginePickerSheet(
    selected: String?,
    state: SystemEnginesState,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.tts_settings_system_engine),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                stringResource(R.string.tts_settings_system_engine_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (!state.loaded) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                ) { LoadingIndicator() }
                return@Column
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    VoiceRow(
                        title = systemEngineLabel(null, state),
                        subtitle = null,
                        selected = selected == null,
                        onClick = { onSelect(null) },
                    )
                }
                items(state.engines, key = SystemTtsEngineInfo::packageName) { engine ->
                    VoiceRow(
                        title = engine.label,
                        subtitle = engine.packageName,
                        selected = engine.packageName == selected,
                        onClick = { onSelect(engine.packageName) },
                    )
                }
                if (state.engines.isEmpty()) {
                    item { Hint(stringResource(R.string.tts_settings_system_engine_empty)) }
                }
            }
        }
    }
}

@Composable
private fun SystemTtsSettingsLink() {
    val context = LocalContext.current
    ListItem(
        onClick = {
            try {
                context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // Some ROMs hide the screen; nothing else to offer.
            }
        },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { Text(stringResource(R.string.tts_settings_system_open)) }
}

@Composable
private fun PreviewButton(playing: Boolean, failed: Boolean, onPreview: (String) -> Unit, onStop: () -> Unit) {
    val sample = stringResource(R.string.tts_settings_preview_sample)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (playing) {
            OutlinedButton(onClick = onStop) {
                Icon(Icons.Rounded.Stop, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.tts_settings_preview_stop))
            }
        } else {
            OutlinedButton(onClick = { onPreview(sample) }) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.tts_settings_preview))
            }
        }
        if (failed) {
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.tts_settings_preview_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
    enabled: Boolean = true,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: value
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                String.format(Locale.ROOT, "%.1f×", shown),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (enabled) {
            ZenSlider(
                value = value,
                onValueChange = { dragging = (it * 10).roundToInt() / 10f },
                valueRange = range,
                steps = steps,
                onValueChangeFinished = {
                    dragging?.let(onChange)
                    dragging = null
                },
            )
        }
    }
}

@Composable
private fun OpenAiFields(
    settings: TtsSettings,
    hasKey: Boolean,
    onUpdate: ((TtsSettings) -> TtsSettings) -> Unit,
    onSaveKey: (String) -> Unit,
    onClearKey: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        AutoSaveField(
            label = stringResource(R.string.tts_settings_openai_base_url),
            initial = settings.openAiBaseUrl,
            keyboardType = KeyboardType.Uri,
            supporting = stringResource(R.string.tts_settings_openai_base_url_hint),
            onCommit = { url -> onUpdate { it.copy(openAiBaseUrl = url.trim().ifEmpty { TtsSettings.DEFAULT_OPENAI_BASE_URL }) } },
        )
        AutoSaveField(
            label = stringResource(R.string.tts_settings_openai_model),
            initial = settings.openAiModel,
            onCommit = { model -> onUpdate { it.copy(openAiModel = model.trim().ifEmpty { TtsSettings.DEFAULT_OPENAI_MODEL }) } },
        )
        AutoSaveField(
            label = stringResource(R.string.tts_settings_openai_voice),
            initial = settings.openAiVoice,
            supporting = OpenAiTtsRequest.builtInVoices.joinToString(", "),
            onCommit = { voice -> onUpdate { it.copy(openAiVoice = voice.trim().ifEmpty { TtsSettings.DEFAULT_OPENAI_VOICE }) } },
        )
        ApiKeyField(hasKey = hasKey, onSave = onSaveKey, onClear = onClearKey)
    }
}

/** Saves shortly after the user stops typing; the stored value never overwrites typing. */
@Composable
private fun AutoSaveField(
    label: String,
    initial: String,
    onCommit: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    supporting: String? = null,
) {
    var text by rememberSaveable(label) { mutableStateOf(initial) }
    LaunchedEffect(text) {
        if (text == initial) return@LaunchedEffect
        delay(500)
        onCommit(text)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        supportingText = supporting?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ApiKeyField(hasKey: Boolean, onSave: (String) -> Unit, onClear: () -> Unit) {
    val key = rememberTextFieldState()
    OutlinedSecureTextField(
        state = key,
        label = { Text(stringResource(R.string.tts_settings_openai_key)) },
        placeholder = { if (hasKey) Text(stringResource(R.string.tts_settings_openai_key_saved)) },
        leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
        supportingText = { Text(stringResource(R.string.tts_settings_openai_key_hint)) },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                onSave(key.text.toString())
                key.clearText()
            },
            enabled = key.text.isNotBlank(),
        ) { Text(stringResource(R.string.tts_settings_openai_key_save)) }
        if (hasKey) {
            TextButton(onClick = onClear) { Text(stringResource(R.string.tts_settings_openai_key_remove)) }
        }
    }
}

@Composable
private fun VoicePickerSheet(
    engine: TtsEngineType,
    systemEngine: String?,
    selected: String?,
    state: VoiceListState,
    onRetry: () -> Unit,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.tts_settings_voice),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.tts_settings_voice_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            )
            when {
                state.engine != engine || state.loading ||
                    (engine == TtsEngineType.SYSTEM && state.systemEngine != systemEngine) -> Row(
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                ) { LoadingIndicator() }
                state.failed -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                ) {
                    Text(stringResource(R.string.tts_settings_voice_failed))
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.tts_settings_retry)) }
                }
                else -> {
                    val filtered = remember(state.voices, query) { filterVoices(state.voices, query) }
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (engine == TtsEngineType.SYSTEM && query.isBlank()) {
                            item {
                                VoiceRow(
                                    title = stringResource(R.string.tts_settings_voice_default),
                                    subtitle = null,
                                    selected = selected == null,
                                    onClick = { onSelect(null) },
                                )
                            }
                        }
                        items(filtered, key = { it.id }) { voice ->
                            VoiceRow(
                                title = voice.name.ifBlank { voice.id },
                                subtitle = voiceSubtitle(voice, showId = engine != TtsEngineType.OFFLINE),
                                selected = voice.id == selected,
                                onClick = { onSelect(voice.id) },
                            )
                        }
                        if (filtered.isEmpty()) {
                            item { Hint(stringResource(R.string.tts_settings_voice_empty)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        selected = selected,
        onClick = onClick,
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = if (selected) {
            { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        modifier = Modifier.padding(horizontal = 8.dp),
    ) { Text(title) }
}

@Composable
private fun voiceSubtitle(voice: TtsVoice, showId: Boolean): String = buildList {
    if (showId) add(voice.id)
    if (voice.locale.isNotBlank()) add(voice.locale)
    voice.gender?.takeIf { it.isNotBlank() }?.let(::add)
    if (voice.requiresNetwork) add(stringResource(R.string.tts_settings_voice_online))
}.distinct().joinToString(" · ")

internal fun filterVoices(voices: List<TtsVoice>, query: String): List<TtsVoice> {
    val q = query.trim()
    if (q.isEmpty()) return voices
    return voices.filter {
        it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) || it.locale.contains(q, ignoreCase = true)
    }
}

@Composable
private fun voiceLabel(settings: TtsSettings, voices: List<TtsVoice>, packs: Map<String, PackState>): String {
    val id = if (settings.engine == TtsEngineType.OFFLINE) {
        // Same fallback as the synthesizer: a voice from a deleted pack, or none, means the
        // first downloaded pack's default voice.
        val installed = OfflineVoicePacks.all.filter { packs[it.id] == PackState.Installed }
        val chosen = settings.offlineVoice?.let(OfflineVoicePacks::parseVoice)?.takeIf { it.first in installed }
        val pack = chosen?.first ?: installed.firstOrNull() ?: return stringResource(R.string.tts_settings_offline_none)
        val sid = chosen?.second ?: pack.defaultSid
        if (pack.speakers.size == 1) return offlinePackName(pack)
        return "${offlinePackName(pack)} · ${pack.speaker(sid)?.name ?: sid}"
    } else {
        settings.voice ?: return stringResource(R.string.tts_settings_voice_default)
    }
    return voices.firstOrNull { it.id == id }?.let { "${it.name} ($id)" } ?: id
}

@Composable
private fun offlinePackName(pack: OfflineVoicePack): String = stringResource(
    when (pack.id) {
        OfflineVoicePacks.KOKORO_ZH.id -> R.string.tts_settings_offline_kokoro
        else -> R.string.tts_settings_offline_xiaoya
    },
)

@Composable
private fun offlinePackSummary(pack: OfflineVoicePack): String {
    val context = LocalContext.current
    val download = Formatter.formatShortFileSize(context, pack.downloadBytes)
    val installed = Formatter.formatShortFileSize(context, pack.installBytes)
    return stringResource(
        when (pack.id) {
            OfflineVoicePacks.KOKORO_ZH.id -> R.string.tts_settings_offline_kokoro_summary
            else -> R.string.tts_settings_offline_xiaoya_summary
        },
        download,
        installed,
    )
}

@Composable
private fun OfflinePacks(
    states: Map<String, PackState>,
    onDownload: (OfflineVoicePack) -> Unit,
    onCancel: (OfflineVoicePack) -> Unit,
    onDelete: (OfflineVoicePack) -> Unit,
    onImport: (OfflineVoicePack, Uri) -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    // The pack whose archive the file picker is choosing.
    var importing by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pack = importing?.let(OfflineVoicePacks::byId)
        importing = null
        if (uri != null && pack != null) onImport(pack, uri)
    }
    OfflineVoicePacks.all.forEach { pack ->
        val state = states[pack.id] ?: PackState.NotInstalled
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(offlinePackName(pack), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        offlinePackSummary(pack),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                when (state) {
                    PackState.NotInstalled, is PackState.Failed ->
                        Button(onClick = { onDownload(pack) }) { Text(stringResource(R.string.tts_settings_offline_download)) }
                    is PackState.Downloading ->
                        OutlinedButton(onClick = { onCancel(pack) }) { Text(stringResource(R.string.tts_settings_offline_cancel)) }
                    PackState.Installed ->
                        TextButton(onClick = { onDelete(pack) }) { Text(stringResource(R.string.tts_settings_offline_delete)) }
                }
            }
            when (state) {
                is PackState.Downloading -> {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(
                            if (state.imported) R.string.tts_settings_offline_import_progress else R.string.tts_settings_offline_progress,
                            Formatter.formatShortFileSize(context, state.downloaded),
                            Formatter.formatShortFileSize(context, state.total),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                is PackState.Failed -> Text(
                    stringResource(
                        when (state.reason) {
                            PackState.Reason.NETWORK -> R.string.tts_settings_offline_failed_network
                            PackState.Reason.CHECKSUM -> R.string.tts_settings_offline_failed_checksum
                            PackState.Reason.NO_SPACE -> R.string.tts_settings_offline_failed_space
                            PackState.Reason.STORAGE -> R.string.tts_settings_offline_failed_storage
                            PackState.Reason.WRONG_FILE -> R.string.tts_settings_offline_failed_wrong_file
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
                PackState.Installed -> Text(
                    stringResource(R.string.tts_settings_offline_installed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                PackState.NotInstalled -> Unit
            }
            if (state == PackState.NotInstalled || state is PackState.Failed) {
                // For when GitHub is slow or blocked: fetch it any way you can, then import it.
                Row(Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = { uriHandler.openUri(pack.url) }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.tts_settings_offline_browser))
                    }
                    TextButton(onClick = {
                        importing = pack.id
                        picker.launch(arrayOf("*/*"))
                    }) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.tts_settings_offline_import))
                    }
                }
                Text(
                    stringResource(R.string.tts_settings_offline_import_hint, pack.url.substringAfterLast('/')),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Hint(stringResource(R.string.tts_settings_offline_source))
}

@Composable
private fun sleepChoiceLabel(minutes: Int): String = when (minutes) {
    SleepTimerOption.OFF -> stringResource(R.string.tts_settings_sleep_off)
    SleepTimerOption.END_OF_CHAPTER -> stringResource(R.string.tts_settings_sleep_end_of_chapter)
    else -> stringResource(R.string.tts_settings_sleep_minutes, minutes)
}
