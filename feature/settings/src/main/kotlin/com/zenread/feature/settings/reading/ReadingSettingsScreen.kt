package com.zenread.feature.settings.reading

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.ComicSettingsRepository
import com.zenread.core.datastore.ReaderSettingsRepository
import com.zenread.core.designsystem.component.IndentSelector
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import com.zenread.feature.fonts.FontPicker
import com.zenread.feature.settings.R
import com.zenread.feature.textrules.TextRulesEntry
import com.zenread.feature.textrules.TextRulesScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ReadingSettingsViewModel @Inject constructor(
    private val repository: ReaderSettingsRepository,
    private val comicRepository: ComicSettingsRepository,
) : ViewModel() {
    val settings: StateFlow<ReaderSettings?> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The book settings with the article typography on top (docs/feeds.md §17). */
    val articleSettings: StateFlow<ReaderSettings?> = repository.articleSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val comicSettings: StateFlow<ComicSettings?> = comicRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun update(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch { repository.update(transform) }
    }

    fun updateArticle(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch { repository.updateArticle(transform) }
    }

    fun updateComic(transform: (ComicSettings) -> ComicSettings) {
        viewModelScope.launch { comicRepository.update(transform) }
    }
}

/**
 * Settings → Reading: layout, fonts, display, controls and comic defaults. A Books / Articles
 * switch on top picks whose layout and fonts are edited; articles have their own (docs/feeds.md
 * §17) and share the rest with books, so those sections only show under Books.
 */
@Composable
fun ReadingSettingsScreen(
    onBack: () -> Unit,
    viewModel: ReadingSettingsViewModel = hiltViewModel(),
) {
    val bookSettings by viewModel.settings.collectAsStateWithLifecycle()
    val articleSettings by viewModel.articleSettings.collectAsStateWithLifecycle()
    val comicSettings by viewModel.comicSettings.collectAsStateWithLifecycle()
    var articles by rememberSaveable { mutableStateOf(false) }
    var rulesOpen by rememberSaveable { mutableStateOf(false) }
    if (rulesOpen) {
        BackHandler { rulesOpen = false }
        TextRulesScreen(onBack = { rulesOpen = false })
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_reading)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
    ) { padding ->
        FontPicker(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            articles = articles,
            header = {
                item(key = "scope") {
                    ScopeSwitch(articles, onSelect = { articles = it })
                }
                val current = (if (articles) articleSettings else bookSettings) ?: return@FontPicker
                val update: ((ReaderSettings) -> ReaderSettings) -> Unit =
                    if (articles) viewModel::updateArticle else viewModel::update
                item(key = if (articles) "layout-articles" else "layout-books") {
                    LayoutSection(current, update, articles)
                }
                if (articles) return@FontPicker
                item(key = "display") {
                    DisplaySection(current, update)
                }
                item(key = "controls") {
                    ControlsSection(current, update)
                }
                item(key = "text-rules") {
                    TextRulesEntry(onClick = { rulesOpen = true }, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                }
                comicSettings?.let { comic ->
                    item(key = "comic") {
                        ComicSection(comic, viewModel::updateComic)
                    }
                }
            },
        )
    }
}

/** Books / Articles: whose layout and fonts the screen edits. */
@Composable
private fun ScopeSwitch(articles: Boolean, onSelect: (Boolean) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val options = listOf(false to R.string.settings_reading_scope_books, true to R.string.settings_reading_scope_articles)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = articles == value,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) { Text(stringResource(label)) }
            }
        }
        Text(
            stringResource(
                if (articles) R.string.settings_reading_scope_articles_summary else R.string.settings_reading_scope_books_summary,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LayoutSection(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    articles: Boolean,
) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.settings_reading_layout),
            style = MaterialTheme.typography.titleLarge,
        )
        Labeled(R.string.settings_reading_font_size, "${(settings.fontScale * 100).roundToInt()}%") {
            ZenSlider(
                value = settings.fontScale,
                onValueChange = { v -> onChange { it.copy(fontScale = (v * 10).roundToInt() / 10f) } },
                valueRange = ReaderSettings.FONT_SCALE_MIN..ReaderSettings.FONT_SCALE_MAX,
                steps = 15,
            )
        }
        Labeled(R.string.settings_reading_line_height, String.format(Locale.ROOT, "%.1f", settings.lineHeight)) {
            ZenSlider(
                value = settings.lineHeight,
                onValueChange = { v -> onChange { it.copy(lineHeight = (v * 10).roundToInt() / 10f) } },
                valueRange = ReaderSettings.LINE_HEIGHT_MIN..ReaderSettings.LINE_HEIGHT_MAX,
                steps = 13,
            )
        }
        Labeled(
            R.string.settings_reading_paragraph_spacing,
            String.format(Locale.ROOT, "%.2f", settings.paragraphSpacing).trimEnd('0').trimEnd('.') + " em",
        ) {
            ZenSlider(
                value = settings.paragraphSpacing,
                onValueChange = { v -> onChange { it.copy(paragraphSpacing = (v * 4).roundToInt() / 4f) } },
                valueRange = ReaderSettings.PARAGRAPH_SPACING_MIN..ReaderSettings.PARAGRAPH_SPACING_MAX,
                steps = 11,
            )
        }
        // Articles never indent and always scroll (ArticleTypography).
        if (!articles) {
            Labeled(R.string.settings_reading_text_indent, null) {
                IndentSelector(
                    value = settings.textIndent,
                    options = ReaderSettings.TEXT_INDENT_OPTIONS,
                    onSelect = { v -> onChange { it.copy(textIndent = v) } },
                )
            }
        }
        Labeled(R.string.settings_reading_margins, "${settings.sideMargin.roundToInt()}%") {
            ZenSlider(
                value = settings.sideMargin,
                onValueChange = { v -> onChange { it.copy(sideMargin = v.roundToInt().toFloat()) } },
                valueRange = ReaderSettings.SIDE_MARGIN_MIN..ReaderSettings.SIDE_MARGIN_MAX,
                steps = 13,
            )
        }
        // One child of the outer column, so the speed's spacing opens and closes with it.
        if (!articles) Column {
            Labeled(R.string.settings_reading_page_turn, null) {
                val options = listOf(
                    PageTurnStyle.SLIDE to R.string.settings_reading_turn_slide,
                    PageTurnStyle.CURL to R.string.settings_reading_turn_curl,
                    PageTurnStyle.SCROLL to R.string.settings_reading_turn_scroll,
                    PageTurnStyle.NONE to R.string.settings_reading_turn_none,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { index, (style, label) ->
                        SegmentedButton(
                            selected = settings.pageTurn == style,
                            onClick = { onChange { it.copy(pageTurn = style) } },
                            shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        ) { Text(stringResource(label)) }
                    }
                }
            }
            // Turns without animation have no speed.
            AnimatedVisibility(
                visible = settings.pageTurn != PageTurnStyle.NONE,
                enter = ZenMotion.expand,
                exit = ZenMotion.collapse,
            ) {
                Labeled(R.string.settings_reading_page_turn_speed, null, Modifier.padding(top = 16.dp)) {
                    val options = listOf(
                        PageTurnSpeed.SLOW to R.string.settings_reading_turn_speed_slow,
                        PageTurnSpeed.STANDARD to R.string.settings_reading_turn_speed_standard,
                        PageTurnSpeed.FAST to R.string.settings_reading_turn_speed_fast,
                        PageTurnSpeed.FASTEST to R.string.settings_reading_turn_speed_fastest,
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, (speed, label) ->
                            SegmentedButton(
                                selected = settings.pageTurnSpeed == speed,
                                onClick = { onChange { it.copy(pageTurnSpeed = speed) } },
                                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                            ) { Text(stringResource(label), maxLines = 1) }
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ControlsSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.settings_reading_controls),
            style = MaterialTheme.typography.titleLarge,
        )
        // The whole row is the switch, not only its small thumb.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .toggleable(
                    value = settings.volumeKeyPaging,
                    role = Role.Switch,
                    onValueChange = { on -> onChange { it.copy(volumeKeyPaging = on) } },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.settings_reading_volume_keys),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(R.string.settings_reading_volume_keys_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.volumeKeyPaging, onCheckedChange = null)
        }
        Labeled(R.string.settings_reading_screen_on, null) {
            Text(
                stringResource(R.string.settings_reading_screen_on_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val options = ReaderSettings.SCREEN_ON_OPTIONS
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                options.forEachIndexed { index, minutes ->
                    SegmentedButton(
                        selected = settings.screenOnMinutes == minutes,
                        onClick = { onChange { it.copy(screenOnMinutes = minutes) } },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        icon = {},
                    ) {
                        Text(
                            when (minutes) {
                                ReaderSettings.SCREEN_ON_SYSTEM -> stringResource(R.string.settings_reading_screen_on_system)
                                ReaderSettings.SCREEN_ON_ALWAYS -> stringResource(R.string.settings_reading_screen_on_always)
                                else -> stringResource(R.string.settings_reading_screen_on_minutes, minutes)
                            },
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Labeled(@StringRes title: Int, value: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(
                stringResource(title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            if (value != null) {
                Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        content()
    }
}
