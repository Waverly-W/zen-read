package com.zenread.feature.settings.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.data.ai.comments.Archetype
import com.zenread.data.ai.comments.HotType
import com.zenread.data.ai.comments.PersonaCatalog
import com.zenread.data.ai.comments.PersonaInfo
import com.zenread.feature.settings.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Entry row under the 书友圈 settings. */
@Composable
internal fun PersonaEntry(onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.persona_entry)) },
            supportingContent = { Text(stringResource(R.string.persona_entry_summary)) },
            trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

private enum class PersonaFilter(val label: Int) {
    ALL(R.string.persona_filter_all),
    CUSTOM(R.string.persona_filter_custom),
    MODIFIED(R.string.persona_filter_modified),
    PINNED(R.string.persona_filter_pinned),
    DISABLED(R.string.persona_filter_disabled),
    ;

    fun accepts(info: PersonaInfo) = when (this) {
        ALL -> true
        CUSTOM -> info.custom
        MODIFIED -> info.modified
        PINNED -> info.pinned
        DISABLED -> !info.enabled
    }
}

/** Settings › AI › 书友圈 › 马甲: the personas that write the comments, with the form to change or add one. */
@Composable
internal fun PersonaScreen(onBack: () -> Unit, viewModel: PersonaViewModel = hiltViewModel()) {
    val personas by viewModel.personas.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    draft?.let {
        PersonaEditorScreen(it, viewModel)
        return
    }

    var language by rememberSaveable {
        mutableStateOf(if (Locale.getDefault().language == "zh") PersonaCatalog.ZH else PersonaCatalog.EN)
    }
    var filterName by rememberSaveable { mutableStateOf(PersonaFilter.ALL.name) }
    val filter = PersonaFilter.valueOf(filterName)
    var query by rememberSaveable { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.persona_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { viewModel.add(language) },
                // The button's text does not reach the accessibility tree, so the icon carries the label.
                icon = { Icon(Icons.Rounded.Add, stringResource(R.string.persona_add)) },
                text = { Text(stringResource(R.string.persona_add)) },
            )
        },
    ) { padding ->
        val all = personas ?: return@Scaffold
        val inLanguage = all.filter { it.language == language }
        val q = query.trim()
        val shown = inLanguage.filter { filter.accepts(it) }.filter {
            q.isEmpty() || it.persona.nick.contains(q, ignoreCase = true) || it.persona.tone.contains(q, ignoreCase = true)
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { Hint(stringResource(R.string.persona_intro)) }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    PersonaCatalog.LANGUAGES.forEachIndexed { i, lang ->
                        SegmentedButton(
                            selected = language == lang,
                            onClick = { language = lang },
                            shape = SegmentedButtonDefaults.itemShape(i, PersonaCatalog.LANGUAGES.size),
                        ) {
                            Text(stringResource(languageLabel(lang), all.count { it.language == lang }))
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.persona_search)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.persona_search_clear)) }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PersonaFilter.entries.forEach { f ->
                        val count = inLanguage.count { f.accepts(it) }
                        FilterChip(
                            selected = filter == f,
                            onClick = { filterName = f.name },
                            label = { Text(stringResource(R.string.persona_filter_count, stringResource(f.label), count)) },
                        )
                    }
                }
            }
            if (shown.isEmpty()) {
                item { Hint(stringResource(if (filter == PersonaFilter.CUSTOM && q.isEmpty()) R.string.persona_empty_custom else R.string.persona_empty)) }
            }
            items(shown, key = { it.persona.id }) { info ->
                PersonaRow(info, onClick = { viewModel.edit(info) }, onEnabled = { viewModel.setEnabled(info.persona.id, it) })
            }
        }
    }
}

@Composable
private fun PersonaRow(info: PersonaInfo, onClick: () -> Unit, onEnabled: (Boolean) -> Unit) {
    val p = info.persona
    val tags = buildList {
        if (info.custom) add(stringResource(R.string.persona_badge_custom))
        if (info.modified) add(stringResource(R.string.persona_badge_modified))
        if (info.pinned) add(stringResource(R.string.persona_badge_pinned))
    }
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            leadingContent = { PersonaAvatar(p.nick, p.avatarSeed, dim = !info.enabled) },
            overlineContent = if (tags.isEmpty()) null else ({ Text(tags.joinToString(" · ")) }),
            headlineContent = {
                Text(
                    "${p.nick}  Lv.${p.level}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (info.enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            supportingContent = {
                Text(
                    "${stringResource(archetypeLabel(p.archetype))} · ${p.tone}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { Switch(checked = info.enabled, onCheckedChange = onEnabled) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Same look as the avatars in the reader's comment panel: a colored circle with the first character. */
@Composable
private fun PersonaAvatar(nick: String, seed: Int, dim: Boolean = false, size: Int = 40) {
    val hue = (abs(seed) % 360).toFloat()
    val background = if (dim) MaterialTheme.colorScheme.outlineVariant else Color.hsl(hue, 0.45f, 0.62f)
    val initial = nick.trim().codePoints().findFirst().orElse('?'.code).let { String(Character.toChars(it)) }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size.dp).background(background, CircleShape)) {
        Text(initial, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun PersonaEditorScreen(draft: PersonaDraft, viewModel: PersonaViewModel) {
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val close = { if (draft.dirty) confirmDiscard = true else viewModel.close() }
    BackHandler(onBack = close)
    val custom = draft.original.custom
    val canRemove = (custom && !draft.isNew) || (!custom && draft.original.modified)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (draft.isNew) R.string.persona_new else R.string.persona_edit)) },
                navigationIcon = {
                    IconButton(onClick = close) { Icon(Icons.Rounded.Close, stringResource(R.string.persona_cancel)) }
                },
                actions = {
                    TextButton(onClick = viewModel::save) { Text(stringResource(R.string.persona_save)) }
                    if (canRemove) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.persona_more)) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (custom) R.string.persona_delete else R.string.persona_restore)) },
                                    onClick = { menu = false; confirmRemove = true },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PersonaAvatar(draft.nick.ifBlank { "?" }, draft.original.persona.avatarSeed, size = 48)
                Column {
                    Text(draft.nick.ifBlank { stringResource(R.string.persona_unnamed) }, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Lv.${draft.level} · ${stringResource(archetypeLabel(draft.archetype))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!custom) Hint(stringResource(R.string.persona_builtin_hint))

            if (draft.isNew) {
                Text(stringResource(R.string.persona_language), style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    PersonaCatalog.LANGUAGES.forEachIndexed { i, lang ->
                        SegmentedButton(
                            selected = draft.language == lang,
                            onClick = { viewModel.update { it.copy(language = lang) } },
                            shape = SegmentedButtonDefaults.itemShape(i, PersonaCatalog.LANGUAGES.size),
                        ) {
                            Text(stringResource(languageName(lang)))
                        }
                    }
                }
            }

            OutlinedTextField(
                value = draft.nick,
                onValueChange = { v -> viewModel.update { it.copy(nick = v) } },
                label = { Text(stringResource(R.string.persona_nick)) },
                isError = draft.showErrors && draft.nickError,
                supportingText = if (draft.showErrors && draft.nickError) ({ Text(stringResource(R.string.persona_nick_error)) }) else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ArchetypePicker(draft.archetype) { a -> viewModel.update { it.copy(archetype = a) } }
            OutlinedTextField(
                value = draft.tone,
                onValueChange = { v -> viewModel.update { it.copy(tone = v) } },
                label = { Text(stringResource(R.string.persona_tone)) },
                isError = draft.showErrors && draft.toneError,
                supportingText = {
                    Text(stringResource(if (draft.showErrors && draft.toneError) R.string.persona_tone_error else R.string.persona_tone_help))
                },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.catchphrases,
                onValueChange = { v -> viewModel.update { it.copy(catchphrases = v) } },
                label = { Text(stringResource(R.string.persona_catchphrases)) },
                supportingText = { Text(stringResource(R.string.persona_catchphrases_help)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.examples,
                onValueChange = { v -> viewModel.update { it.copy(examples = v) } },
                label = { Text(stringResource(R.string.persona_examples)) },
                supportingText = { Text(stringResource(R.string.persona_examples_help)) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(stringResource(R.string.persona_likes), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HotType.entries.forEach { type ->
                    FilterChip(
                        selected = type in draft.likes,
                        onClick = { viewModel.update { it.copy(likes = if (type in it.likes) it.likes - type else it.likes + type) } },
                        label = { Text(stringResource(hotTypeLabel(type))) },
                    )
                }
            }
            Hint(stringResource(R.string.persona_likes_help))

            LengthSlider(draft) { min, max -> viewModel.update { it.copy(minLength = min, maxLength = max) } }
            StepSlider(
                label = { stringResource(R.string.persona_level, it) },
                value = draft.level,
                range = 1..12,
            ) { v -> viewModel.update { it.copy(level = v) } }
            StepSlider(
                label = { stringResource(R.string.persona_activity, it) },
                value = (draft.activity * 100).roundToInt(),
                range = 5..100,
                step = 5,
            ) { v -> viewModel.update { it.copy(activity = v / 100.0) } }
            Hint(stringResource(R.string.persona_activity_help))
            StepSlider(
                label = { stringResource(R.string.persona_emoji, it) },
                value = (draft.emoji * 100).roundToInt(),
                range = 0..100,
                step = 5,
            ) { v -> viewModel.update { it.copy(emoji = v / 100.0) } }
            StepSlider(
                label = { stringResource(R.string.persona_typo, it) },
                value = (draft.typo * 100).roundToInt(),
                range = 0..50,
                step = 1,
            ) { v -> viewModel.update { it.copy(typo = v / 100.0) } }

            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    SwitchRow(stringResource(R.string.persona_enabled), draft.enabled) { v -> viewModel.update { it.copy(enabled = v) } }
                    SwitchRow(stringResource(R.string.persona_pinned, stringResource(languageName(draft.language))), draft.pinned) { v ->
                        viewModel.update { it.copy(pinned = v) }
                    }
                }
            }
            Hint(stringResource(R.string.persona_pinned_help))
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.persona_discard_title)) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; viewModel.close() }) { Text(stringResource(R.string.persona_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.persona_keep_editing)) }
            },
        )
    }
    if (confirmRemove) {
        val name = draft.original.persona.nick
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = {
                Text(stringResource(if (custom) R.string.persona_delete_title else R.string.persona_restore_title, name))
            },
            text = {
                Text(
                    if (custom) {
                        stringResource(R.string.persona_delete_body)
                    } else {
                        stringResource(R.string.persona_restore_body, viewModel.default(draft.original.persona.id)?.nick ?: name)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; viewModel.remove() }) {
                    Text(stringResource(if (custom) R.string.persona_delete else R.string.persona_restore))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.persona_keep_editing)) }
            },
        )
    }
}

@Composable
private fun ArchetypePicker(value: Archetype, onPick: (Archetype) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.persona_archetype)) },
                supportingContent = { Text(stringResource(archetypeLabel(value)) + " — " + stringResource(archetypeHelp(value))) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Archetype.entries.forEach { a ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(archetypeLabel(a)))
                            Text(
                                stringResource(archetypeHelp(a)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { open = false; onPick(a) },
                )
            }
        }
    }
}

@Composable
private fun LengthSlider(draft: PersonaDraft, onChange: (Int, Int) -> Unit) {
    val english = draft.language == PersonaCatalog.EN
    val limit = if (english) 100 else 200
    var range by remember(draft.minLength, draft.maxLength, limit) {
        mutableStateOf(draft.minLength.coerceIn(1, limit - 1).toFloat()..draft.maxLength.coerceIn(2, limit).toFloat())
    }
    val min = range.start.roundToInt()
    val max = range.endInclusive.roundToInt().coerceAtLeast(min + 1)
    Text(
        stringResource(if (english) R.string.persona_length_words else R.string.persona_length_chars, min, max),
        style = MaterialTheme.typography.bodyMedium,
    )
    RangeSlider(
        value = range,
        onValueChange = { range = it },
        valueRange = 1f..limit.toFloat(),
        onValueChangeFinished = { onChange(min, max) },
    )
}

@Composable
private fun StepSlider(label: @Composable (Int) -> String, value: Int, range: IntRange, step: Int = 1, onChange: (Int) -> Unit) {
    var current by remember(value) { mutableFloatStateOf(value.coerceIn(range).toFloat()) }
    val rounded = ((current / step).roundToInt() * step).coerceIn(range)
    Column {
        Text(label(rounded), style = MaterialTheme.typography.bodyMedium)
        ZenSlider(
            value = current,
            onValueChange = { current = it },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
            onValueChangeFinished = { onChange(rounded) },
        )
    }
}

private fun languageLabel(language: String) = if (language == PersonaCatalog.EN) R.string.persona_pool_en else R.string.persona_pool_zh

private fun languageName(language: String) = if (language == PersonaCatalog.EN) R.string.persona_books_en else R.string.persona_books_zh

internal fun archetypeLabel(a: Archetype): Int = when (a) {
    Archetype.DETECTIVE -> R.string.archetype_detective
    Archetype.ROASTER -> R.string.archetype_roaster
    Archetype.LITERARY -> R.string.archetype_literary
    Archetype.SHIPPER -> R.string.archetype_shipper
    Archetype.PROTAGONIST_FAN -> R.string.archetype_protagonist_fan
    Archetype.VILLAIN_FAN -> R.string.archetype_villain_fan
    Archetype.NEWBIE -> R.string.archetype_newbie
    Archetype.VETERAN -> R.string.archetype_veteran
    Archetype.CHEERLEADER -> R.string.archetype_cheerleader
    Archetype.SHARP_TONGUE -> R.string.archetype_sharp_tongue
    Archetype.MEME -> R.string.archetype_meme
    Archetype.CRIER -> R.string.archetype_crier
    Archetype.NUMBERS -> R.string.archetype_numbers
    Archetype.CONTRARIAN -> R.string.archetype_contrarian
    Archetype.LURKER -> R.string.archetype_lurker
}

private fun archetypeHelp(a: Archetype): Int = when (a) {
    Archetype.DETECTIVE -> R.string.archetype_detective_help
    Archetype.ROASTER -> R.string.archetype_roaster_help
    Archetype.LITERARY -> R.string.archetype_literary_help
    Archetype.SHIPPER -> R.string.archetype_shipper_help
    Archetype.PROTAGONIST_FAN -> R.string.archetype_protagonist_fan_help
    Archetype.VILLAIN_FAN -> R.string.archetype_villain_fan_help
    Archetype.NEWBIE -> R.string.archetype_newbie_help
    Archetype.VETERAN -> R.string.archetype_veteran_help
    Archetype.CHEERLEADER -> R.string.archetype_cheerleader_help
    Archetype.SHARP_TONGUE -> R.string.archetype_sharp_tongue_help
    Archetype.MEME -> R.string.archetype_meme_help
    Archetype.CRIER -> R.string.archetype_crier_help
    Archetype.NUMBERS -> R.string.archetype_numbers_help
    Archetype.CONTRARIAN -> R.string.archetype_contrarian_help
    Archetype.LURKER -> R.string.archetype_lurker_help
}

private fun hotTypeLabel(t: HotType): Int = when (t) {
    HotType.TWIST -> R.string.hot_twist
    HotType.HYPE -> R.string.hot_hype
    HotType.TEARS -> R.string.hot_tears
    HotType.FUNNY -> R.string.hot_funny
    HotType.QUOTE -> R.string.hot_quote
    HotType.GRIPE -> R.string.hot_gripe
    HotType.FORESHADOW -> R.string.hot_foreshadow
    HotType.ICONIC -> R.string.hot_iconic
    HotType.DEBUT -> R.string.hot_debut
    HotType.SHIP -> R.string.hot_ship
    HotType.ANGST -> R.string.hot_angst
    HotType.CREEPY -> R.string.hot_creepy
    HotType.DAILY -> R.string.hot_daily
}
