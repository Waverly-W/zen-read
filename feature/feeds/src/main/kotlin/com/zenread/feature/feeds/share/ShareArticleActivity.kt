package com.zenread.feature.feeds.share

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.datastore.AppearanceSettingsRepository
import com.zenread.core.designsystem.theme.ZenReadTheme
import com.zenread.data.feeds.save.SaveFailure
import com.zenread.feature.feeds.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Receives a web address from the system share sheet (`ACTION_SEND`, `text/plain`), saves the
 * article to the shelf and shows the progress in a small card over the sharing app
 * (docs/feeds.md §6.1). It never opens the main screen unless the reader taps "Open".
 */
@AndroidEntryPoint
class ShareArticleActivity : ComponentActivity() {
    @Inject lateinit var appearanceRepository: AppearanceSettingsRepository

    private val viewModel: ShareArticleViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_SEND) {
            // The activity is exported; read the extras defensively.
            val text = runCatching { intent.getStringExtra(Intent.EXTRA_TEXT) }.getOrNull()
            viewModel.start(text)
        } else {
            finish()
            return
        }
        // A handful of values that DataStore keeps in memory after the first read.
        val initial = runBlocking { appearanceRepository.settings.first() }
        setContent {
            val appearance by appearanceRepository.settings.collectAsStateWithLifecycle(initial)
            ZenReadTheme(
                darkTheme = appearance.themeMode.isDark(isSystemInDarkTheme()),
                dynamicColor = appearance.dynamicColor,
                darkStyle = appearance.darkStyle,
                accent = appearance.accent,
            ) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                ShareSheet(
                    state = state,
                    onDismiss = ::finish,
                    onOpen = { bookId -> openBook(bookId) },
                    onOpenInBrowser = { url -> openInBrowser(url) },
                )
            }
        }
    }

    /** Another share while this card is still up: show that one instead. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            viewModel.start(runCatching { intent.getStringExtra(Intent.EXTRA_TEXT) }.getOrNull(), replace = true)
        }
    }

    private fun openBook(bookId: Long) {
        startActivity(openBookIntent(this, bookId))
        finish()
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // No browser: nothing else to offer.
        }
        finish()
    }

    internal companion object {
        // The app's launcher activity opens a book from these extras; same contract as the
        // home-screen widgets (feature:widget WidgetLinks), which MainActivity already handles.
        private const val ACTION_OPEN = "com.zenread.action.OPEN_FROM_WIDGET"
        private const val EXTRA_TARGET = "com.zenread.widget.TARGET"
        private const val EXTRA_BOOK_ID = "com.zenread.widget.BOOK_ID"
        private const val TARGET_BOOK = "book"

        fun openBookIntent(context: Context, bookId: Long): Intent {
            val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
                ?: ComponentName(context.packageName, "${context.packageName}.MainActivity")
            return Intent(ACTION_OPEN).apply {
                component = launcher
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_TARGET, TARGET_BOOK)
                putExtra(EXTRA_BOOK_ID, bookId)
            }
        }
    }
}

@Composable
private fun ShareSheet(
    state: ShareUiState,
    onDismiss: () -> Unit,
    onOpen: (Long) -> Unit,
    onOpenInBrowser: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                // Taps on the card must not dismiss it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                when (state) {
                    ShareUiState.Idle, is ShareUiState.Saving -> Saving((state as? ShareUiState.Saving)?.url)
                    is ShareUiState.Saved -> Saved(state, onDismiss, onOpen)
                    is ShareUiState.Failed -> Failed(state, onDismiss, onOpenInBrowser)
                }
            }
        }
    }
}

@Composable
private fun Saving(url: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.share_saving), style = MaterialTheme.typography.titleMedium)
            if (url != null) UrlLine(url)
        }
    }
}

@Composable
private fun Saved(state: ShareUiState.Saved, onDismiss: () -> Unit, onOpen: (Long) -> Unit) {
    Text(
        stringResource(if (state.alreadyExisted) R.string.share_already_saved else R.string.share_saved),
        style = MaterialTheme.typography.titleMedium,
    )
    UrlLine(state.url)
    Buttons {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_close)) }
        Button(onClick = { onOpen(state.bookId) }) { Text(stringResource(R.string.share_open)) }
    }
}

@Composable
private fun Failed(state: ShareUiState.Failed, onDismiss: () -> Unit, onOpenInBrowser: (String) -> Unit) {
    Text(stringResource(R.string.share_failed), style = MaterialTheme.typography.titleMedium)
    Text(
        text = failureMessage(state),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    Buttons {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_close)) }
        if (state.url != null && state.reason != SaveFailure.INVALID_URL) {
            Button(onClick = { onOpenInBrowser(state.url) }) { Text(stringResource(R.string.share_open_in_browser)) }
        }
    }
}

@Composable
private fun failureMessage(state: ShareUiState.Failed): String = when (state.reason) {
    null -> stringResource(R.string.share_no_url)
    SaveFailure.INVALID_URL -> stringResource(R.string.share_failure_invalid_url)
    SaveFailure.NETWORK -> stringResource(R.string.share_failure_network)
    SaveFailure.HTTP_ERROR -> stringResource(R.string.share_failure_http, state.httpCode ?: 0)
    SaveFailure.UNSUPPORTED_PAGE -> stringResource(R.string.share_failure_unsupported)
    SaveFailure.EXTRACTION_FAILED -> stringResource(R.string.share_failure_extraction)
    SaveFailure.NO_ARTICLE -> stringResource(R.string.share_failure_no_article)
    SaveFailure.IMPORT_FAILED -> stringResource(R.string.share_failure_import)
}

@Composable
private fun UrlLine(url: String) {
    Text(
        text = url,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun Buttons(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) { content() }
}
