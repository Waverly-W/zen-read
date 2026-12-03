package com.zenread.feature.settings.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.comments.CommentOptions
import com.zenread.data.ai.comments.Density
import com.zenread.data.ai.settings.AiSettings
import com.zenread.feature.settings.R
import kotlin.math.roundToInt

/** Today's spending and the estimate shown under the daily limit. */
data class CommentUsage(val commentsToday: Int, val tokensToday: Long, val tokensPerComment: Double?)

/** Settings › AI › 书友圈 (docs/ai-comments.md §11.1). */
@Composable
internal fun CommentSettingsCard(
    settings: AiSettings,
    usage: CommentUsage,
    onChange: ((CommentOptions) -> CommentOptions) -> Unit,
) {
    val options = settings.comments
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SwitchRow(stringResource(R.string.comments_enabled), options.enabled) { checked -> onChange { it.copy(enabled = checked) } }
            if (!options.enabled) {
                Column(Modifier.padding(horizontal = 16.dp)) { Hint(stringResource(R.string.comments_intro)) }
                return@Column
            }
            CommentModelRow(settings) { ref -> onChange { it.copy(model = ref) } }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                IntSlider(
                    label = { stringResource(R.string.comments_daily_limit, it) },
                    value = options.dailyLimit,
                    range = 50..2_000,
                    step = 50,
                ) { v -> onChange { it.copy(dailyLimit = v) } }
                val perComment = usage.tokensPerComment ?: ESTIMATED_TOKENS_PER_COMMENT
                Hint(
                    stringResource(
                        R.string.comments_daily_estimate,
                        formatTokens((options.dailyLimit * perComment).toLong()),
                        usage.commentsToday,
                        formatTokens(usage.tokensToday),
                    ),
                )
                IntSlider(
                    label = { stringResource(R.string.comments_chapter_max, it) },
                    value = options.chapterMax,
                    range = 10..150,
                    step = 10,
                ) { v -> onChange { it.copy(chapterMax = v) } }
                IntSlider(
                    label = { stringResource(R.string.comments_sentence_max, it) },
                    value = options.sentenceMax,
                    range = 1..20,
                    step = 1,
                ) { v -> onChange { it.copy(sentenceMax = v) } }
                IntSlider(
                    label = { stringResource(R.string.comments_lookahead, it) },
                    value = options.lookahead,
                    range = CommentOptions.LOOKAHEAD_RANGE.first..CommentOptions.LOOKAHEAD_RANGE.last,
                    step = 1,
                ) { v -> onChange { it.copy(lookahead = v) } }
                Text(stringResource(R.string.comments_density), style = MaterialTheme.typography.bodyMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    Density.entries.forEachIndexed { i, density ->
                        SegmentedButton(
                            selected = options.density == density,
                            onClick = { onChange { it.copy(density = density) } },
                            shape = SegmentedButtonDefaults.itemShape(i, Density.entries.size),
                        ) {
                            Text(stringResource(densityLabel(density)))
                        }
                    }
                }
            }
            SwitchRow(stringResource(R.string.comments_popularity), options.popularityCurve) { checked ->
                onChange { it.copy(popularityCurve = checked) }
            }
            SwitchRow(stringResource(R.string.comments_unmetered), options.unmeteredOnly) { checked ->
                onChange { it.copy(unmeteredOnly = checked) }
            }
            Column(Modifier.padding(horizontal = 16.dp)) { Hint(stringResource(R.string.comments_per_book_hint)) }
        }
    }
}

private const val ESTIMATED_TOKENS_PER_COMMENT = 430.0

internal fun densityLabel(density: Density): Int = when (density) {
    Density.QUIET -> R.string.comments_density_quiet
    Density.NORMAL -> R.string.comments_density_normal
    Density.LIVELY -> R.string.comments_density_lively
}

internal fun formatTokens(tokens: Long): String = when {
    tokens >= 1_000_000 -> "%.1fM".format(tokens / 1_000_000.0)
    tokens >= 1_000 -> "${(tokens / 1_000.0).roundToInt()}k"
    else -> tokens.toString()
}

@Composable
private fun IntSlider(
    label: @Composable (Int) -> String,
    value: Int,
    range: IntRange,
    step: Int,
    onChange: (Int) -> Unit,
) {
    var current by remember(value) { mutableFloatStateOf(value.coerceIn(range).toFloat()) }
    val rounded = ((current / step).roundToInt() * step).coerceIn(range)
    Text(label(rounded), style = MaterialTheme.typography.bodyMedium)
    ZenSlider(
        value = current,
        onValueChange = { current = it },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
        onValueChangeFinished = { onChange(rounded) },
    )
}

@Composable
private fun CommentModelRow(settings: AiSettings, onPick: (ModelRef?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val default = stringResource(R.string.comments_model_default)
    val options = listOf<Pair<String, () -> Unit>>(default to { onPick(null) }) +
        settings.providers.filter { it.enabled }.flatMap { provider ->
            provider.models.map { model -> "${provider.name} · $model" to { onPick(ModelRef(provider.id, model)) } }
        }
    val value = settings.comments.model?.takeIf { settings.resolvedCommentModel == it }
        ?.let { "${settings.provider(it.providerId)?.name.orEmpty()} · ${it.model}" } ?: default
    Box {
        Surface(onClick = { open = true }, color = MaterialTheme.colorScheme.surfaceContainer) {
            ListItem(
                supportingContent = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Text(stringResource(R.string.comments_model))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (label, action) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
            }
        }
    }
}
