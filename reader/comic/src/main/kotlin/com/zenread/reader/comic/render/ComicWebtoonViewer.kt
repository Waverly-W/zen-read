package com.zenread.reader.comic.render

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.maxBitmapSize
import coil3.size.Dimension
import coil3.size.Size
import com.zenread.core.model.ComicWebtoonGap
import com.zenread.reader.comic.ComicPage
import com.zenread.reader.comic.ComicSource
import com.zenread.reader.comic.PageSize
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/** Space between pages for [ComicWebtoonGap.SMALL] (§5.3). */
private val SMALL_GAP = 8.dp

/** Strips loaded beyond the last visible one (§5.4), on top of LazyColumn's own prefetch. */
private const val PRELOAD_ITEMS = 3

/**
 * The webtoon (continuous vertical scroll) viewer (docs/comic-reader.md §5.3, §6).
 *
 * Pages are shown at the viewer's width in a `LazyColumn`. A page whose decoded height (at the
 * viewer's width, never upscaled) is over 2048 px is split into strips decoded separately with
 * `BitmapRegionDecoder`, so only the visible part of an 800×40000 page is in memory. Pages of
 * unknown size take one screen's height until [sizes] has them; the position is kept when they
 * become known or the width changes.
 *
 * - [onTap] gets the tap position normalised to the viewer (0–1). A tap that stops a fling and a
 *   long press are not taps.
 * - [onPositionChange] is called as the user scrolls (or after [ComicWebtoonState.goTo]) with the
 *   page at the top of the viewport and the offset into it (0–100, one decimal); not for the
 *   initial position. Debounce it before saving progress (§9.2).
 *
 * TODO(comic P2, §5.3): zoom for webtoon — scale the whole list with graphicsLayer (1–3×, double
 * tap 1×/2×), convert vertical drags to listState.scrollBy(dy / scale), fling with a decay
 * animation (Mihon WebtoonRecyclerView). Not implemented.
 */
@Composable
fun ComicWebtoonViewer(
    source: ComicSource,
    sizes: List<PageSize?>,
    gap: ComicWebtoonGap,
    background: Color,
    state: ComicWebtoonState,
    onTap: (x: Float, y: Float) -> Unit,
    onPositionChange: (page: Int, offset: Float) -> Unit,
    modifier: Modifier = Modifier,
    images: ComicImageLoader = rememberComicImageLoader(),
    sourceKey: String = rememberComicSourceKey(source),
) {
    val pages = source.pages
    ComicSourceAttachment(images, sourceKey, source)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnPositionChange by rememberUpdatedState(onPositionChange)

    LaunchedEffect(state) {
        var first = true
        snapshotFlow {
            state.index?.takeIf { it.itemCount > 0 }
                ?.positionOf(state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset)
        }
            .filterNotNull()
            .map { ComicWebtoonPosition(it.page, (it.offset * 10).roundToInt() / 10f) }
            .distinctUntilChanged()
            .collect {
                state.currentPage = it.page
                state.currentOffset = it.offset
                if (first) first = false else currentOnPositionChange(it.page, it.offset)
            }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(background)) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1)
        val heightPx = constraints.maxHeight.coerceAtLeast(1)
        val gapPx = with(LocalDensity.current) { if (gap == ComicWebtoonGap.SMALL) SMALL_GAP.roundToPx() else 0 }
        val index = remember(sizes, pages.size, widthPx, heightPx, gapPx) {
            ComicStripIndex.build(sizes, pages.size, widthPx, heightPx, gapPx)
        }
        SideEffect {
            state.viewportHeightPx = heightPx
            if (state.index !== index) {
                val previous = state.index
                val anchor = state.pending
                    ?: previous?.let { ComicWebtoonPosition(state.currentPage, state.currentOffset) }
                state.index = index
                state.pending = null
                if (anchor != null && index.itemCount > 0) {
                    val (item, px) = index.locate(anchor.page, anchor.offset)
                    // Only move when the layout change actually shifted the anchor; a page further
                    // down learning its size must not interrupt a fling.
                    if (item != state.list.firstVisibleItemIndex || abs(px - state.list.firstVisibleItemScrollOffset) > 1) {
                        state.list.requestScrollToItem(item, px)
                    }
                }
            }
        }

        val context = LocalContext.current
        val preloads = rememberComicRenderPreloads(sourceKey)
        LaunchedEffect(index, sourceKey) {
            snapshotFlow { state.list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { last ->
                    val wanted = LinkedHashMap<String, () -> Job>()
                    for (i in last + 1..minOf(last + PRELOAD_ITEMS, index.itemCount - 1)) {
                        val strip = index.strips[i]
                        wanted["${strip.page}:${strip.strip}/${strip.stripCount}@$widthPx"] = {
                            images.imageLoader.enqueue(
                                comicWebtoonRequest(context, sourceKey, pages[strip.page], sizes.getOrNull(strip.page), strip, widthPx).build(),
                            ).job
                        }
                    }
                    preloads.update(wanted)
                }
        }

        LazyColumn(
            state = state.list,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state) {
                    awaitEachGesture {
                        // Initial pass: see whether a fling was running before the list stops it.
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val wasScrolling = state.list.isScrollInProgress
                        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                        val quick = up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                        if (!wasScrolling && quick) {
                            currentOnTap(up.position.x / size.width, up.position.y / size.height)
                        }
                    }
                },
        ) {
            items(
                count = index.itemCount,
                key = { i -> index.strips[i].let { "${it.page}:${it.strip}" } },
                contentType = { i -> if (index.strips[i].known) 0 else 1 },
            ) { i ->
                val strip = index.strips[i]
                ComicWebtoonItem(
                    strip = strip,
                    page = pages[strip.page],
                    size = sizes.getOrNull(strip.page),
                    widthPx = widthPx,
                    background = background,
                    images = images,
                    sourceKey = sourceKey,
                )
            }
        }
    }
}

/**
 * Request for one webtoon item; preloading builds the same one so the memory cache hits.
 *
 * - Unknown size: the whole page at the viewer's width (shown top-aligned in a placeholder).
 * - A page in one strip: the whole page decoded at min(page width, viewer width).
 * - A strip: the band decoded with BitmapRegionDecoder at a power-of-two sample size.
 */
internal fun comicWebtoonRequest(
    context: Context,
    sourceKey: String,
    page: ComicPage,
    size: PageSize?,
    strip: ComicStrip,
    widthPx: Int,
): ImageRequest.Builder {
    val builder = ImageRequest.Builder(context)
        .maxBitmapSize(Size(COMIC_MAX_BITMAP_SIDE, COMIC_MAX_BITMAP_SIDE))
    return when {
        !strip.known || size == null ->
            builder.data(ComicPageRef(sourceKey, page)).size(Size(Dimension(widthPx), Dimension.Undefined))
        strip.isWholePage -> {
            val w = min(size.width, widthPx)
            val h = (size.height.toLong() * w / size.width).toInt().coerceAtLeast(1)
            builder.data(ComicPageRef(sourceKey, page)).size(w, h)
        }
        else -> builder
            .data(ComicStripRef(sourceKey, page, strip.top, strip.bottom, comicStripSampleSize(size.width, min(size.width, widthPx))))
            // The strip is decoded by the fetcher at its own size; a fixed request size keeps the
            // memory cache key independent of layout.
            .size(Size.ORIGINAL)
    }
}

@Composable
private fun ComicWebtoonItem(
    strip: ComicStrip,
    page: ComicPage,
    size: PageSize?,
    widthPx: Int,
    background: Color,
    images: ComicImageLoader,
    sourceKey: String,
) {
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().exactHeightPx(strip.itemHeightPx), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxWidth().exactHeightPx(strip.heightPx)) {
            val request = remember(strip, page, size, widthPx, sourceKey) {
                comicWebtoonRequest(context, sourceKey, page, size, strip, widthPx).build()
            }
            val known = strip.known && size != null
            val painter = rememberAsyncImagePainter(
                model = request,
                imageLoader = images.imageLoader,
                contentScale = if (known) ContentScale.FillBounds else ContentScale.FillWidth,
            )
            val painterState by painter.state.collectAsState()
            if (painterState is AsyncImagePainter.State.Error) {
                ComicImageError(
                    name = page.name,
                    background = background,
                    onRetry = { painter.restart() },
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                Image(
                    painter = painter,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = if (known) ContentScale.FillBounds else ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                )
            }
        }
    }
}

/** Exactly [px] pixels high, so item heights match [ComicStripIndex] without dp rounding. */
private fun Modifier.exactHeightPx(px: Int): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val placeable = measurable.measure(Constraints.fixed(width, px))
    layout(width, px) { placeable.place(0, 0) }
}
