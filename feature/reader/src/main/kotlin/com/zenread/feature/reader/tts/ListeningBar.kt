package com.zenread.feature.reader.tts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsPlaybackState
import com.zenread.data.tts.TtsStatus
import com.zenread.feature.reader.R
import com.zenread.feature.reader.rememberLastNonNull
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class ListeningBarViewModel @Inject constructor(
    private val controller: TtsPlaybackController,
) : ViewModel() {
    val state: StateFlow<TtsPlaybackState> = controller.state
    fun togglePlayPause() = controller.togglePlayPause()
    fun stop() = controller.stop()
}

/**
 * Mini player for read-aloud that continues outside the reader (§17): book, chapter,
 * play/pause and stop. Tapping it opens the book, which takes the session back.
 */
@Composable
fun ListeningBar(
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ListeningBarViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = state.active && state.book != null,
        enter = ZenMotion.enterFromBottom,
        exit = ZenMotion.exitToBottom,
        modifier = modifier,
    ) {
        val shown = rememberLastNonNull(state.takeIf { it.book != null }) ?: return@AnimatedVisibility
        val book = shown.book ?: return@AnimatedVisibility
        Surface(
            onClick = { onOpenBook(book.bookId) },
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            ) {
                Box(
                    Modifier
                        .height(48.dp)
                        .aspectRatio(2f / 3f)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val cover = book.coverPath
                    if (cover != null) {
                        AsyncImage(model = File(cover), contentDescription = null, contentScale = ContentScale.Crop)
                    } else {
                        Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        shown.chapter?.takeIf { it.isNotBlank() } ?: stringResource(R.string.reader_listening_now),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = viewModel::togglePlayPause) {
                    when (shown.status) {
                        TtsStatus.PREPARING -> LoadingIndicator(Modifier.size(24.dp))
                        TtsStatus.PLAYING -> Icon(Icons.Rounded.Pause, stringResource(R.string.reader_tts_pause))
                        else -> Icon(Icons.Rounded.PlayArrow, stringResource(R.string.reader_tts_play))
                    }
                }
                IconButton(onClick = viewModel::stop) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.reader_tts_stop))
                }
            }
        }
    }
}
