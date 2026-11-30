package com.zenread.feature.settings.reading

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.ComicTapScheme
import com.zenread.feature.settings.R

/** A choice in the comic section: a label and an optional one-line description. */
internal data class ComicOption<T>(val value: T, @StringRes val label: Int, @StringRes val description: Int? = null)

/** The default reading modes, in the order of docs/comic-reader.md §6. */
internal val comicReadingModeOptions: List<ComicOption<ComicReadingMode>> = listOf(
    ComicOption(ComicReadingMode.PAGED_LTR, R.string.settings_comic_mode_ltr),
    ComicOption(ComicReadingMode.PAGED_RTL, R.string.settings_comic_mode_rtl),
    ComicOption(ComicReadingMode.PAGED_VERTICAL, R.string.settings_comic_mode_vertical),
    ComicOption(ComicReadingMode.WEBTOON, R.string.settings_comic_mode_webtoon),
)

/** The tap zone layouts of §8.1; descriptions follow `ComicTapZones.baseRegions`. */
internal val comicTapSchemeOptions: List<ComicOption<ComicTapScheme>> = listOf(
    ComicOption(ComicTapScheme.THIRDS, R.string.settings_comic_tap_thirds, R.string.settings_comic_tap_thirds_summary),
    ComicOption(ComicTapScheme.L_SHAPE, R.string.settings_comic_tap_l_shape, R.string.settings_comic_tap_l_shape_summary),
    ComicOption(ComicTapScheme.KINDLE, R.string.settings_comic_tap_kindle, R.string.settings_comic_tap_kindle_summary),
    ComicOption(ComicTapScheme.EDGE, R.string.settings_comic_tap_edge, R.string.settings_comic_tap_edge_summary),
    ComicOption(ComicTapScheme.DISABLED, R.string.settings_comic_tap_disabled, R.string.settings_comic_tap_disabled_summary),
)

/**
 * Settings → Reading → Comics: global defaults for the native comic reader
 * (`ComicSettingsRepository`). Per-book choices made in the reader override the defaults.
 */
@Composable
internal fun ComicSection(settings: ComicSettings, onChange: ((ComicSettings) -> ComicSettings) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.settings_comic),
            style = MaterialTheme.typography.titleLarge,
        )
        SwitchRow(
            title = R.string.settings_comic_legacy_reader,
            summary = R.string.settings_comic_legacy_reader_summary,
            checked = settings.useLegacyReader,
            onCheckedChange = { on -> onChange { it.copy(useLegacyReader = on) } },
        )
        RadioChoice(
            title = R.string.settings_comic_mode,
            summary = R.string.settings_comic_mode_summary,
            options = comicReadingModeOptions,
            selected = settings.readingMode,
            onSelect = { value -> onChange { it.copy(readingMode = value) } },
        )
        SwitchRow(
            title = R.string.settings_comic_auto_detect,
            summary = R.string.settings_comic_auto_detect_summary,
            checked = settings.autoDetectMode,
            onCheckedChange = { on -> onChange { it.copy(autoDetectMode = on) } },
        )
        RadioChoice(
            title = R.string.settings_comic_tap,
            summary = R.string.settings_comic_tap_summary,
            options = comicTapSchemeOptions,
            selected = settings.tapScheme,
            onSelect = { value -> onChange { it.copy(tapScheme = value) } },
        )
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun SwitchRow(
    @StringRes title: Int,
    @StringRes summary: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(
                stringResource(summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun <T> RadioChoice(
    @StringRes title: Int,
    @StringRes summary: Int,
    options: List<ComicOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Text(
            stringResource(summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.selectableGroup()) {
            options.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = option.value == selected,
                            role = Role.RadioButton,
                            onClick = { onSelect(option.value) },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = option.value == selected, onClick = null)
                    Column(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(stringResource(option.label), style = MaterialTheme.typography.bodyLarge)
                        option.description?.let {
                            Text(
                                stringResource(it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
