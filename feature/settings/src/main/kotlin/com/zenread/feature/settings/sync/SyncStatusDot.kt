package com.zenread.feature.settings.sync

import android.text.format.DateUtils
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.data.sync.SyncBackend
import com.zenread.data.sync.SyncManager
import com.zenread.data.sync.SyncSettingsRepository
import com.zenread.data.sync.engine.SyncPhase
import com.zenread.data.sync.transport.SyncErrorKind
import com.zenread.feature.settings.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** What the dot on the library title shows. */
sealed interface SyncDotState {
    data class Syncing(val phase: SyncPhase) : SyncDotState
    data class Synced(val at: Long) : SyncDotState
    data class Failed(val kind: SyncErrorKind, val lastSuccessAt: Long?) : SyncDotState
    data object Never : SyncDotState
}

@HiltViewModel
class SyncStatusViewModel @Inject constructor(
    settings: SyncSettingsRepository,
    private val manager: SyncManager,
) : ViewModel() {
    /** Null while sync is off (no service chosen): no dot then. */
    val state: StateFlow<SyncDotState?> = combine(settings.settings, settings.status, manager.progress) { s, status, progress ->
        val error = status.lastError
        when {
            s.backend == SyncBackend.NONE -> null
            progress != null -> SyncDotState.Syncing(progress.phase)
            error != null -> SyncDotState.Failed(error, status.lastSuccessAt)
            status.lastSuccessAt != null -> SyncDotState.Synced(status.lastSuccessAt!!)
            else -> SyncDotState.Never
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Called each time the home screen comes into view. */
    fun onEnter() = manager.syncOnOpen()

    fun syncNow() = manager.syncNow()
}

/**
 * Syncs each time the screen holding it starts (app opened or brought back, reader closed).
 * Keep it composed for as long as the home screen is, whatever the tab.
 */
@Composable
fun SyncOnEnterEffect(viewModel: SyncStatusViewModel = hiltViewModel()) {
    LifecycleStartEffect(viewModel) {
        viewModel.onEnter()
        onStopOrDispose {}
    }
}

/**
 * A small dot after the library title: pulsing while a sync runs, green once synced, red after
 * a failure, grey before the first sync; nothing while sync is off. Tapping it shows the status
 * with "Sync now" and a way to the sync settings.
 */
@Composable
fun SyncStatusDot(
    onOpenSyncSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SyncStatusViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val current = state ?: return
    var open by remember { mutableStateOf(false) }
    val label = current.label()
    val color = when (current) {
        is SyncDotState.Syncing -> MaterialTheme.colorScheme.primary
        is SyncDotState.Synced -> SYNCED_GREEN
        is SyncDotState.Failed -> MaterialTheme.colorScheme.error
        SyncDotState.Never -> MaterialTheme.colorScheme.outline
    }
    // The State itself, read only in the draw layer below: the pulse redraws the dot each frame
    // without recomposing (and re-reading the label of) the whole thing.
    val pulse: State<Float>? = if (current is SyncDotState.Syncing) {
        val transition = rememberInfiniteTransition(label = "sync-dot")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "sync-dot-alpha",
        )
    } else {
        null
    }
    Box(modifier.padding(start = 4.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClickLabel = label, role = Role.Button) { open = true },
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer { alpha = pulse?.value ?: 1f }
                    .clip(CircleShape)
                    .background(color),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(label) }, onClick = {}, enabled = false)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sync_now)) },
                leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null) },
                enabled = current !is SyncDotState.Syncing,
                onClick = { open = false; viewModel.syncNow() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sync_dot_settings)) },
                leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                onClick = { open = false; onOpenSyncSettings() },
            )
        }
    }
}

@Composable
private fun SyncDotState.label(): String {
    fun ago(at: Long) =
        DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    return when (this) {
        is SyncDotState.Syncing -> stringResource(R.string.sync_running, stringResource(phase.labelRes()))
        is SyncDotState.Synced -> stringResource(R.string.sync_last_success, ago(at))
        is SyncDotState.Failed -> stringResource(R.string.sync_last_error, stringResource(kind.messageRes()))
        SyncDotState.Never -> stringResource(R.string.sync_never)
    }
}

private val SYNCED_GREEN = Color(0xFF3FA66B)
