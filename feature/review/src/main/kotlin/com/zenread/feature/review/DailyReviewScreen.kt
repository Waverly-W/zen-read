package com.zenread.feature.review

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.HighlightColor
import com.zenread.data.review.ReviewCandidate
import com.zenread.data.review.ReviewFeedback
import com.zenread.data.review.ReviewSession
import com.zenread.feature.quotecard.QuoteCardContent
import com.zenread.feature.quotecard.QuoteCardSheet
import com.zenread.feature.quotecard.R as QuoteCardR

/**
 * Daily review (or a theme review): one highlight per screen, answered with more often / less
 * often / never / next. Ends on a completion page with the review streak.
 */
@Composable
fun DailyReviewScreen(
    key: DailyReviewKey,
    onBack: () -> Unit,
    onOpenBook: (bookId: Long, cfi: String) -> Unit,
    onOpenTheme: (DailyReviewKey) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: DailyReviewViewModel = hiltViewModel<DailyReviewViewModel, DailyReviewViewModel.Factory>(
        key = "daily-review-${key.filter.key}",
        creationCallback = { it.create(key.filter) },
    ),
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val speaking by viewModel.speaking.collectAsStateWithLifecycle()
    val themes by viewModel.themes.collectAsStateWithLifecycle()
    val colorNames by viewModel.colorNames.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var quoteCard by remember { mutableStateOf<QuoteCardContent?>(null) }
    var showThemes by rememberSaveable { mutableStateOf(false) }
    val isDaily = key.filter.isAll

    val messages = mapOf(
        ReviewFeedback.MORE to stringResource(R.string.review_feedback_more),
        ReviewFeedback.LESS to stringResource(R.string.review_feedback_less),
        ReviewFeedback.NEVER to stringResource(R.string.review_feedback_never),
    )
    val undoLabel = stringResource(R.string.review_undo)
    LaunchedEffect(viewModel) {
        viewModel.notices.collect { notice ->
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                message = messages[notice.feedback].orEmpty(),
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.undo(notice.undo)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title(key, session, colorNames), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.review_back))
                    }
                },
                actions = {
                    if (isDaily) {
                        IconButton(onClick = { viewModel.loadThemes(); showThemes = true }) {
                            Icon(Icons.Rounded.Category, stringResource(R.string.review_themes))
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.review_settings))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = session,
            transitionSpec = { ZenMotion.fadeThrough(motion) },
            // Loading, cards, done: a new card within the session is the pane's own transition.
            contentKey = { it?.let { shown -> shown.cards.isEmpty() to shown.finished } },
            label = "review",
        ) { current ->
            when {
                current == null -> Box(modifier, Alignment.Center) { LoadingIndicator() }
                current.cards.isEmpty() -> EmptyState(
                    icon = Icons.Rounded.FormatQuote,
                    title = stringResource(if (isDaily) R.string.review_empty_title else R.string.review_theme_empty_title),
                    body = stringResource(if (isDaily) R.string.review_empty_body else R.string.review_theme_empty_body),
                    modifier = modifier,
                )
                current.finished -> CompletionPane(
                    session = current,
                    isDaily = isDaily,
                    onThemes = { viewModel.loadThemes(); showThemes = true },
                    onClose = onBack,
                    modifier = modifier,
                )
                else -> ReviewPane(
                    session = current,
                    speaking = speaking,
                    onAnswer = viewModel::answer,
                    onSpeak = viewModel::toggleSpeech,
                    onOpen = { viewModel.stopSpeech(); onOpenBook(it.bookId, it.cfi) },
                    onShare = {
                        quoteCard = QuoteCardContent(
                            quote = it.body,
                            note = it.noteUnderBody,
                            chapter = it.chapter,
                            bookTitle = it.bookTitle,
                            author = it.author,
                        )
                    },
                    modifier = modifier,
                )
            }
        }
    }

    quoteCard?.let { content -> QuoteCardSheet(content = content, onDismiss = { quoteCard = null }) }

    if (showThemes) {
        ReviewThemeSheet(
            themes = themes,
            colorNames = colorNames,
            onPick = { showThemes = false; onOpenTheme(it) },
            onDismiss = { showThemes = false },
        )
    }
}

@Composable
private fun title(key: DailyReviewKey, session: ReviewSession?, colorNames: Map<String, String>): String = when {
    key.bookId != null -> session?.cards?.firstOrNull()?.candidate?.bookTitle ?: stringResource(R.string.review_themes)
    key.color != null -> stringResource(R.string.review_color_title, colorName(key.color, colorNames))
    key.tag != null -> "#${key.tag}"
    else -> stringResource(R.string.review_title)
}

@Composable
private fun ReviewPane(
    session: ReviewSession,
    speaking: String?,
    onAnswer: (ReviewCandidate, ReviewFeedback) -> Unit,
    onSpeak: (ReviewCandidate) -> Unit,
    onOpen: (ReviewCandidate) -> Unit,
    onShare: (ReviewCandidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = session.cards.first { !it.done }.candidate
    val motion = MaterialTheme.motionScheme
    Column(
        modifier = modifier.padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LinearWavyProgressIndicator(
                progress = { session.doneCount.toFloat() / session.total },
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.review_progress, session.doneCount + 1, session.total),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedContent(
            targetState = card,
            transitionSpec = { ZenMotion.fadeThrough(motion) },
            contentKey = { it.uuid },
            modifier = Modifier.weight(1f).widthIn(max = 640.dp),
            label = "review-card",
        ) { shown ->
            ReviewCardView(
                candidate = shown,
                speaking = speaking == shown.uuid,
                onSpeak = { onSpeak(shown) },
                onOpen = { onOpen(shown) },
                onShare = { onShare(shown) },
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onAnswer(card, ReviewFeedback.LESS) }, modifier = Modifier.weight(1f)) {
                    ButtonContent(Icons.Rounded.ThumbDown, R.string.review_less)
                }
                FilledTonalButton(onClick = { onAnswer(card, ReviewFeedback.MORE) }, modifier = Modifier.weight(1f)) {
                    ButtonContent(Icons.Rounded.ThumbUp, R.string.review_more)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onAnswer(card, ReviewFeedback.NEVER) }, modifier = Modifier.weight(1f)) {
                    ButtonContent(Icons.Rounded.Block, R.string.review_never)
                }
                Button(onClick = { onAnswer(card, ReviewFeedback.NEXT) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.review_next))
                }
            }
        }
    }
}

@Composable
private fun ButtonContent(icon: androidx.compose.ui.graphics.vector.ImageVector, @StringRes label: Int) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
    Text(stringResource(label), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing), maxLines = 1)
}

@Composable
private fun ReviewCardView(
    candidate: ReviewCandidate,
    speaking: Boolean,
    onSpeak: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .height(IntrinsicSize.Min)
                    .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
            ) {
                Box(
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(hexColor(candidate.color)),
                )
                Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        candidate.body,
                        style = MaterialTheme.typography.titleLarge,
                        fontFamily = FontFamily.Serif,
                    )
                    candidate.noteUnderBody?.let { note ->
                        Text(note, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    Column(Modifier.padding(top = 8.dp)) {
                        Text(
                            candidate.bookTitle,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val byline = listOf(candidate.author, candidate.chapter).filter { it.isNotBlank() }.joinToString(" · ")
                        if (byline.isNotEmpty()) {
                            Text(
                                byline,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onSpeak) {
                    if (speaking) {
                        Icon(Icons.Rounded.Stop, stringResource(R.string.review_stop_reading))
                    } else {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.review_read_aloud))
                    }
                }
                IconButton(onClick = onShare) {
                    Icon(Icons.Rounded.FormatQuote, stringResource(QuoteCardR.string.quotecard_action))
                }
                Box(Modifier.weight(1f))
                TextButton(onClick = onOpen) {
                    ButtonContent(Icons.AutoMirrored.Rounded.MenuBook, R.string.review_open)
                }
            }
        }
    }
}

@Composable
private fun CompletionPane(
    session: ReviewSession,
    isDaily: Boolean,
    onThemes: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(112.dp)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.TaskAlt,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(
            stringResource(if (isDaily) R.string.review_done_title else R.string.review_theme_done_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        if (session.streak > 0) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.LocalFireDepartment, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(
                        pluralStringResource(R.plurals.review_streak, session.streak, session.streak),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
        Text(
            stringResource(if (isDaily) R.string.review_done_body else R.string.review_theme_done_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isDaily) {
                OutlinedButton(onClick = onThemes) { Text(stringResource(R.string.review_themes)) }
            }
            Button(onClick = onClose) { Text(stringResource(R.string.review_done_close)) }
        }
    }
}

/**
 * Name of a highlight color for titles: the reader's own name when they gave one, otherwise the
 * built-in name; unknown colors (from sync) get a generic name.
 */
@Composable
internal fun colorName(hex: String, custom: Map<String, String> = emptyMap()): String = custom[hex.uppercase()] ?: stringResource(
    when (HighlightColor.entries.firstOrNull { it.hex.equals(hex, ignoreCase = true) }) {
        HighlightColor.YELLOW -> R.string.review_color_yellow
        HighlightColor.GREEN -> R.string.review_color_green
        HighlightColor.BLUE -> R.string.review_color_blue
        HighlightColor.PINK -> R.string.review_color_pink
        HighlightColor.PURPLE -> R.string.review_color_purple
        null -> R.string.review_color_other
    },
)

internal fun hexColor(hex: String) = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0xF6C945))
