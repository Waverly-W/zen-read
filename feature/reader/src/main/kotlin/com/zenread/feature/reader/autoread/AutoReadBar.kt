package com.zenread.feature.reader.autoread

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.SwapContent
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.designsystem.motion.rememberLastNonNull
import com.zenread.feature.reader.R
import kotlinx.coroutines.delay

/**
 * Auto reading's controls over the page: slower, faster, stop, and pause / resume as the
 * toolbar's FAB. While running they leave after a moment; paused they stay.
 * Emits nothing while hidden, so the bars stacked with it do not move.
 */
@Composable
internal fun AutoReadBar(
    /** False while the menu covers the bar's place. */
    visible: Boolean,
    state: AutoReadState,
    onToggle: () -> Unit,
    onSlower: () -> Unit,
    onFaster: () -> Unit,
    onStop: () -> Unit,
    onNoticeShown: () -> Unit,
) {
    val accessibility = LocalAccessibilityManager.current
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(state.phase, state.reveals) {
        revealed = state.phase != AutoReadPhase.OFF
        if (state.phase != AutoReadPhase.RUNNING) return@LaunchedEffect
        // Longer for readers who asked the system for more time (TalkBack, switch access).
        delay(
            accessibility?.calculateRecommendedTimeoutMillis(CONTROLS_MS, containsIcons = true, containsText = true, containsControls = true)
                ?: CONTROLS_MS,
        )
        revealed = false
    }
    // Ended: nothing else is left on the page, so the message goes by itself.
    LaunchedEffect(state.notice, state.phase) {
        if (state.notice == null || state.phase != AutoReadPhase.OFF) return@LaunchedEffect
        delay(NOTICE_MS)
        onNoticeShown()
    }
    AnimatedVisibility(visible && state.notice != null, enter = ZenMotion.popIn, exit = ZenMotion.popOut) {
        rememberLastNonNull(state.notice)?.let { notice ->
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    noticeText(notice),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
    AnimatedVisibility(
        visible = visible && revealed && state.phase != AutoReadPhase.OFF,
        enter = ZenMotion.enterFromBottom,
        exit = ZenMotion.exitToBottom,
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
            floatingActionButton = {
                FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = onToggle) {
                    SwapContent(state.phase == AutoReadPhase.RUNNING) { running ->
                        Icon(
                            if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            stringResource(if (running) R.string.auto_read_pause else R.string.auto_read_resume),
                        )
                    }
                }
            },
        ) {
            IconButton(onClick = onSlower, enabled = state.speed > AutoReadSpeed.STEPS.first()) {
                Icon(Icons.Rounded.Remove, stringResource(R.string.auto_read_slower))
            }
            val speed = AutoReadSpeed.label(state.speed)
            val description = stringResource(R.string.auto_read_speed, speed)
            Text(
                speed,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .widthIn(min = 48.dp)
                    .semantics { contentDescription = description },
            )
            IconButton(onClick = onFaster, enabled = state.speed < AutoReadSpeed.STEPS.last()) {
                Icon(Icons.Rounded.Add, stringResource(R.string.auto_read_faster))
            }
            IconButton(onClick = onStop) {
                Icon(Icons.Rounded.Close, stringResource(R.string.auto_read_stop))
            }
        }
    }
}

@Composable
private fun noticeText(notice: AutoReadNotice): String = when (notice) {
    AutoReadNotice.END -> stringResource(R.string.auto_read_notice_end)
    AutoReadNotice.IDLE -> (AUTO_READ_IDLE_MS / 60_000).toInt().let { pluralStringResource(R.plurals.auto_read_notice_idle, it, it) }
    AutoReadNotice.UNSUPPORTED -> stringResource(R.string.auto_read_notice_unsupported)
}

private const val CONTROLS_MS = 3_000L
private const val NOTICE_MS = 4_000L
