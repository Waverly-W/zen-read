package com.zenread.feature.reader.comic

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ComicBackground
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme
import com.zenread.core.model.ComicWebtoonGap
import com.zenread.core.model.EffectiveComicSettings
import com.zenread.core.model.PageTurnSpeed
import com.zenread.feature.reader.R

/**
 * 「阅读方式」 sheet (docs/comic-reader.md §11). Reading mode, page fit, double page and its offset
 * are saved for this book;
 * gap, tap zones and background have no per-book value and change the defaults for all comics;
 * the page-turn speed is the one books use too.
 * Every change applies at once.
 */
@Composable
internal fun ComicSettingsSheet(
    settings: EffectiveComicSettings,
    global: ComicSettings,
    hasBookSettings: Boolean,
    onReadingMode: (ComicReadingMode) -> Unit,
    onScaleType: (ComicScaleType) -> Unit,
    onDoublePage: (ComicDoublePage) -> Unit,
    onSpreadOffset: (Int) -> Unit,
    onGlobal: ((ComicSettings) -> ComicSettings) -> Unit,
    turnSpeed: PageTurnSpeed,
    onTurnSpeed: (PageTurnSpeed) -> Unit,
    onSetDefault: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    /** A PDF read as a comic: back to the PDF reader. */
    onOpenAsPdf: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Choices(
                title = R.string.comic_reading_mode,
                options = READING_MODES,
                selected = settings.readingMode,
                onSelect = onReadingMode,
            )
            if (settings.readingMode == ComicReadingMode.WEBTOON) {
                Choices(
                    title = R.string.comic_webtoon_gap,
                    options = GAPS,
                    selected = settings.webtoonGap,
                    onSelect = { gap -> onGlobal { it.copy(webtoonGap = gap) } },
                )
            } else {
                Choices(
                    title = R.string.comic_scale,
                    options = SCALE_TYPES,
                    selected = settings.scaleType,
                    onSelect = onScaleType,
                )
            }
            if (settings.readingMode == ComicReadingMode.PAGED_LTR || settings.readingMode == ComicReadingMode.PAGED_RTL) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Choices(
                        title = R.string.comic_double_page,
                        options = DOUBLE_PAGES,
                        selected = settings.doublePage,
                        onSelect = onDoublePage,
                    )
                    Text(
                        stringResource(R.string.comic_double_page_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (settings.doublePage != ComicDoublePage.OFF) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.comic_spread_offset),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        // Only the parity matters (ComicSpreads.pair).
                        Switch(
                            checked = settings.spreadOffset.mod(2) == 1,
                            onCheckedChange = { onSpreadOffset(if (it) 1 else 0) },
                        )
                    }
                }
            }
            Choices(
                title = R.string.reader_page_turn_speed,
                options = TURN_SPEEDS,
                selected = turnSpeed,
                onSelect = onTurnSpeed,
            )
            Choices(
                title = R.string.comic_tap_zones,
                options = TAP_SCHEMES,
                selected = settings.tapScheme,
                onSelect = { scheme -> onGlobal { it.copy(tapScheme = scheme) } },
            )
            if (settings.tapScheme != ComicTapScheme.DISABLED) {
                Choices(
                    title = R.string.comic_tap_invert,
                    options = TAP_INVERTS,
                    selected = settings.tapInvert,
                    onSelect = { invert -> onGlobal { it.copy(tapInvert = invert) } },
                )
            }
            Choices(
                title = R.string.comic_background,
                options = BACKGROUNDS,
                selected = settings.background,
                onSelect = { background -> onGlobal { it.copy(background = background) } },
            )

            Text(
                stringResource(R.string.comic_settings_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                // Disabled once there is nothing to do, which also confirms that it worked.
                OutlinedButton(onClick = onReset, enabled = hasBookSettings, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.comic_reset))
                }
                Button(
                    onClick = onSetDefault,
                    enabled = settings.readingMode != global.readingMode || settings.scaleType != global.scaleType ||
                        settings.doublePage != global.doublePage,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.comic_set_default))
                }
            }
            if (onOpenAsPdf != null) {
                TextButton(onClick = onOpenAsPdf, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.comic_open_as_pdf))
                }
            }
        }
    }
}

@Composable
private fun <T> Choices(@StringRes title: Int, options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = value == selected,
                    onClick = { if (value != selected) onSelect(value) },
                    label = { Text(stringResource(label)) },
                )
            }
        }
    }
}

private val READING_MODES = listOf(
    ComicReadingMode.PAGED_LTR to R.string.comic_mode_ltr,
    ComicReadingMode.PAGED_RTL to R.string.comic_mode_rtl,
    ComicReadingMode.PAGED_VERTICAL to R.string.comic_mode_vertical,
    ComicReadingMode.WEBTOON to R.string.comic_mode_webtoon,
)

/** MVP scale types (§6); the others come in P2. */
private val SCALE_TYPES = listOf(
    ComicScaleType.FIT_SCREEN to R.string.comic_scale_fit_screen,
    ComicScaleType.FIT_WIDTH to R.string.comic_scale_fit_width,
    ComicScaleType.ORIGINAL to R.string.comic_scale_original,
)

private val DOUBLE_PAGES = listOf(
    ComicDoublePage.AUTO to R.string.comic_double_page_auto,
    ComicDoublePage.ON to R.string.comic_double_page_on,
    ComicDoublePage.OFF to R.string.comic_double_page_off,
)

private val GAPS = listOf(
    ComicWebtoonGap.NONE to R.string.comic_gap_none,
    ComicWebtoonGap.SMALL to R.string.comic_gap_small,
)

private val TURN_SPEEDS = listOf(
    PageTurnSpeed.SLOW to R.string.reader_turn_speed_slow,
    PageTurnSpeed.STANDARD to R.string.reader_turn_speed_standard,
    PageTurnSpeed.FAST to R.string.reader_turn_speed_fast,
    PageTurnSpeed.FASTEST to R.string.reader_turn_speed_fastest,
)

private val TAP_SCHEMES = listOf(
    ComicTapScheme.THIRDS to R.string.comic_tap_thirds,
    ComicTapScheme.L_SHAPE to R.string.comic_tap_l_shape,
    ComicTapScheme.KINDLE to R.string.comic_tap_kindle,
    ComicTapScheme.EDGE to R.string.comic_tap_edge,
    ComicTapScheme.DISABLED to R.string.comic_tap_disabled,
)

private val TAP_INVERTS = listOf(
    ComicTapInvert.NONE to R.string.comic_invert_none,
    ComicTapInvert.HORIZONTAL to R.string.comic_invert_horizontal,
    ComicTapInvert.VERTICAL to R.string.comic_invert_vertical,
    ComicTapInvert.BOTH to R.string.comic_invert_both,
)

private val BACKGROUNDS = listOf(
    ComicBackground.AUTO to R.string.comic_background_auto,
    ComicBackground.BLACK to R.string.comic_background_black,
    ComicBackground.WHITE to R.string.comic_background_white,
    ComicBackground.GRAY to R.string.comic_background_gray,
)
