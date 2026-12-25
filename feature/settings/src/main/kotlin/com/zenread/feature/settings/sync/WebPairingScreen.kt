package com.zenread.feature.settings.sync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.component.rememberScreenLockCheck
import com.zenread.data.sync.pairing.PairingAccount
import com.zenread.data.sync.pairing.PairingProblem
import com.zenread.data.sync.pairing.PairingResult
import com.zenread.data.sync.pairing.PairingScan
import com.zenread.feature.settings.R
import kotlinx.serialization.Serializable

/** Connects the web client by scanning its QR code. */
@Serializable
data object WebPairingKey : NavKey

@Composable
fun WebPairingScreen(onBack: () -> Unit) = WebPairingScreen(onBack, hiltViewModel())

@Composable
internal fun WebPairingScreen(onBack: () -> Unit, viewModel: WebPairingViewModel) {
    val current by viewModel.step.collectAsStateWithLifecycle()
    val send = rememberScreenLockCheck(
        title = stringResource(R.string.pair_unlock_title),
        subtitle = stringResource(R.string.pair_unlock_subtitle),
        onPassed = viewModel::send,
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.pair_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val step = current) {
                PairingStep.Checking -> Waiting(R.string.pair_checking)
                is PairingStep.Sending -> Waiting(R.string.pair_sending)
                is PairingStep.Blocked -> Message(Icons.Rounded.ErrorOutline, stringResource(R.string.pair_blocked), stringResource(step.problem.messageRes()), MaterialTheme.colorScheme.error) {
                    Button(onClick = viewModel::check) { Text(stringResource(R.string.pair_check_again)) }
                }
                is PairingStep.Scanning -> Scanning(step.seen, viewModel::onScanned)
                is PairingStep.Confirming -> Confirming(step.account, onSend = send, onCancel = viewModel::scanAgain)
                is PairingStep.Done -> if (step.result == PairingResult.SENT) {
                    Message(Icons.Rounded.CheckCircle, stringResource(R.string.pair_sent), stringResource(R.string.pair_sent_body), MaterialTheme.colorScheme.primary) {
                        Button(onClick = onBack) { Text(stringResource(R.string.pair_done)) }
                    }
                } else {
                    Message(Icons.Rounded.ErrorOutline, stringResource(R.string.pair_not_sent), stringResource(step.result.messageRes()), MaterialTheme.colorScheme.error) {
                        Button(onClick = viewModel::scanAgain) { Text(stringResource(R.string.pair_scan_again)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Waiting(@StringRes text: Int) {
    LoadingIndicator(Modifier.padding(top = 48.dp))
    Text(stringResource(text), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun Message(icon: ImageVector, title: String, body: String, tint: Color, actions: @Composable () -> Unit) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 32.dp).size(48.dp))
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 480.dp))
    actions()
}

@Composable
private fun Scanning(seen: PairingScan?, onText: (String) -> Unit) {
    val context = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) {
        if (!allowed && !asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        }
    }
    // Back from the system's settings page.
    LifecycleResumeEffect(Unit) {
        allowed = granted()
        onPauseOrDispose {}
    }
    when {
        broken -> Message(Icons.Rounded.PhotoCamera, stringResource(R.string.pair_no_camera), stringResource(R.string.pair_no_camera_body), MaterialTheme.colorScheme.onSurfaceVariant) {}
        !allowed -> Message(Icons.Rounded.PhotoCamera, stringResource(R.string.pair_camera_needed), stringResource(R.string.pair_camera_needed_body), MaterialTheme.colorScheme.onSurfaceVariant) {
            // After a second refusal the system no longer asks, so the button leads to its settings.
            Button(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) {
                Text(stringResource(R.string.pair_open_settings))
            }
        }
        else -> {
            Text(stringResource(R.string.pair_scan_body), style = MaterialTheme.typography.bodyMedium)
            QrScanner(onText, onUnavailable = { broken = true }, Modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.extraLarge))
            val hint = when (seen) {
                PairingScan.NewerVersion -> R.string.pair_code_newer
                null -> return
                else -> R.string.pair_code_unknown
            }
            Text(stringResource(hint), color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

@Composable
private fun Confirming(account: PairingAccount, onSend: () -> Unit, onCancel: () -> Unit) {
    Icon(Icons.Rounded.Computer, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
    Text(stringResource(R.string.pair_confirm_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Fact(R.string.sync_webdav_url, account.url)
            if (account.folder.isNotEmpty()) Fact(R.string.pair_folder, account.folder)
            Fact(R.string.sync_username, account.username)
            Fact(R.string.sync_password, stringResource(R.string.pair_password_included))
        }
    }
    Text(stringResource(R.string.pair_confirm_body), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.widthIn(max = 480.dp))
    if (account.local) {
        Text(stringResource(R.string.pair_local), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 480.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onCancel) { Text(stringResource(R.string.pair_cancel)) }
        Button(onClick = onSend) { Text(stringResource(R.string.pair_send)) }
    }
}

@Composable
private fun Fact(@StringRes label: Int, value: String) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@StringRes
private fun PairingProblem.messageRes(): Int = when (this) {
    PairingProblem.NOT_WEBDAV -> R.string.pair_problem_not_webdav
    PairingProblem.NOT_HTTPS -> R.string.pair_problem_not_https
    PairingProblem.INCOMPLETE -> R.string.pair_problem_incomplete
    PairingProblem.NOT_ALLOWED -> R.string.pair_problem_not_allowed
    PairingProblem.WRONG_PASSWORD -> R.string.pair_problem_password
    PairingProblem.DIGEST_ONLY -> R.string.pair_problem_digest
    PairingProblem.FORBIDDEN -> R.string.pair_problem_forbidden
    PairingProblem.NO_DATA -> R.string.pair_problem_no_data
    PairingProblem.RATE_LIMITED -> R.string.pair_problem_rate_limited
    PairingProblem.UNREACHABLE -> R.string.pair_problem_unreachable
    PairingProblem.SERVER_ERROR -> R.string.pair_problem_server
}

@StringRes
private fun PairingResult.messageRes(): Int = when (this) {
    PairingResult.EXPIRED -> R.string.pair_result_expired
    PairingResult.ALREADY_USED -> R.string.pair_result_used
    PairingResult.OFFLINE -> R.string.pair_result_offline
    PairingResult.SENT, PairingResult.FAILED -> R.string.pair_result_failed
}
