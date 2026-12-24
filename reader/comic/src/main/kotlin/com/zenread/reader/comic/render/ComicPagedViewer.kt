package com.zenread.reader.comic.render

import android.content.Context
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.maxBitmapSize
import coil3.size.Size
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicZoomStart
import com.zenread.reader.comic.ComicPage
import com.zenread.reader.comic.ComicSource
import com.zenread.reader.comic.ComicSpread
import com.zenread.reader.comic.ComicSpreads
import com.zenread.reader.comic.PageSize
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable

/** Zoom reached by a double tap (§8.2). */
const val COMIC_DOUBLE_TAP_ZOOM = 2.5f

/** Largest pinch zoom, relative to the fitted page (Mihon allows 5×). */
const val COMIC_MAX_ZOOM = 5f

/**
 * The paged comic viewer (docs/comic-reader.md §5, §6, §8.2): one page per screen in a
 * `HorizontalPager` (left to right, or right to left with `reverseLayout`) or a `VerticalPager`.
 *
 * - Pinch to zoom up to [COMIC_MAX_ZOOM]×; double tap zooms to [COMIC_DOUBLE_TAP_ZOOM]× at the tap
 *   point and back. Zoomed in, a drag pans the page and only turns the page once the page's edge
 *   has been reached (telephoto hands unconsumed pan to the pager).
 * - [onTap] gets the tap position normalised to the viewer (0–1 on each axis). It is not called
 *   for double taps or during pinch / pan gestures.
 * - [onPageChange] is called when the pager comes to rest on a different page (a swipe, a tap turn
 *   or [ComicPagedState.goTo]); not for the page it starts on.
 * - Pages within three ahead and one behind are loaded in advance (§5.4).
 * - Pages larger than four screens or with a side above 4096 px are extracted to a file and
 *   decoded in tiles; other pages are decoded at the size they are shown, at most 1.5 screens.
 *
 * - Double page (§6, [doublePage]; left-to-right and right-to-left only): pages are paired by
 *   [ComicSpreads.pair] with [spreadOffset] and ComicInfo's [infoDoublePages], and a pair is shown
 *   side by side (right to left puts the later page on the left), each half fitted to its half of
 *   the screen and meeting in the middle; the pair zooms as one. Single screens (the cover, wide
 *   pages) are shown as usual.
 *
 * [sizes] are the pages' pixel sizes, null while unknown; they decide scaling, start position,
 * pairing and which pages are tiled, so pass them in as they become known.
 * [ComicReadingMode.WEBTOON] is shown as [ComicReadingMode.PAGED_VERTICAL]; use
 * [ComicWebtoonViewer] for it.
 */
@Composable
fun ComicPagedViewer(
    source: ComicSource,
    sizes: List<PageSize?>,
    mode: ComicReadingMode,
    scaleType: ComicScaleType,
    zoomStart: ComicZoomStart,
    background: Color,
    state: ComicPagedState,
    onTap: (x: Float, y: Float) -> Unit,
    onPageChange: (page: Int) -> Unit,
    modifier: Modifier = Modifier,
    doublePage: ComicDoublePage = ComicDoublePage.OFF,
    spreadOffset: Int = 0,
    infoDoublePages: Set<Int> = emptySet(),
    images: ComicImageLoader = rememberComicImageLoader(),
    sourceKey: String = rememberComicSourceKey(source),
) {
    val pages = source.pages
    ComicSourceAttachment(images, sourceKey, source)
    SideEffect { state.pageCount = pages.size }

    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnPageChange by rememberUpdatedState(onPageChange)
    LaunchedEffect(state) {
        snapshotFlow { state.settledPage }
            .distinctUntilChanged()
            .drop(1)
            .collect { currentOnPageChange(it) }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.pager.settledPage to state.pager.isScrollInProgress }
            .collect { (screen, scrolling) -> state.onPagerMoved(screen, scrolling) }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(background)) {
        val viewport = PageSize(constraints.maxWidth.coerceAtLeast(1), constraints.maxHeight.coerceAtLeast(1))
        val rightToLeft = mode == ComicReadingMode.PAGED_RTL
        val context = LocalContext.current

        val horizontal = mode == ComicReadingMode.PAGED_LTR || mode == ComicReadingMode.PAGED_RTL
        val paired = horizontal && ComicSpreads.enabled(doublePage, maxWidth.value, maxHeight.value)
        val spreads = remember(paired, sizes, spreadOffset, infoDoublePages, pages.size) {
            if (paired) ComicSpreads.pair(List(pages.size) { sizes.getOrNull(it) }, spreadOffset, infoDoublePages) else null
        }
        SideEffect { state.setSpreads(spreads) }

        ComicPagedPreloader(
            context = context,
            source = source,
            sizes = sizes,
            viewport = viewport,
            scaleType = scaleType,
            state = state,
            settledScreen = state.pager.settledPage,
            spreads = spreads,
            images = images,
            sourceKey = sourceKey,
        )

        val outerDirection = LocalLayoutDirection.current
        val onPageTap = { offset: Offset -> currentOnTap(offset.x / viewport.width, offset.y / viewport.height) }
        val onZoomChange = { zoomed: Boolean -> state.isZoomed = zoomed }
        // Cleared only by the page that set it: the old page may dispose after the new one attached.
        val onZoomControl = { control: suspend (Boolean) -> Unit, attach: Boolean ->
            if (attach) state.zoomCurrent = control else if (state.zoomCurrent === control) state.zoomCurrent = null
        }
        val pageContent: @Composable (Int) -> Unit = { screen ->
            CompositionLocalProvider(LocalLayoutDirection provides outerDirection) {
                val onScreen = state.pagesOn(screen)
                val index = onScreen.first()
                if (onScreen.size == 2) {
                    ComicPagedSpread(
                        pages = onScreen,
                        source = source,
                        sizes = sizes,
                        viewport = viewport,
                        rightToLeft = rightToLeft,
                        background = background,
                        images = images,
                        sourceKey = sourceKey,
                        isCurrent = screen == state.pager.settledPage,
                        onTap = onPageTap,
                        onZoomChange = onZoomChange,
                        onZoomControl = onZoomControl,
                    )
                    return@CompositionLocalProvider
                }
                val page = pages[index]
                ComicPagedPage(
                    page = page,
                    size = sizes.getOrNull(index),
                    viewport = viewport,
                    scaleType = scaleType,
                    zoomStart = zoomStart,
                    rightToLeft = rightToLeft,
                    background = background,
                    source = source,
                    images = images,
                    sourceKey = sourceKey,
                    isCurrent = screen == state.pager.settledPage,
                    onTap = onPageTap,
                    onZoomChange = onZoomChange,
                    onZoomControl = onZoomControl,
                )
            }
        }
        // The end of a swipe follows the reader's page-turn speed, like tap turns.
        val fling = PagerDefaults.flingBehavior(
            state = state.pager,
            snapAnimationSpec = comicTurnSpring(state.durationScale, Spring.StiffnessMediumLow, visibilityThreshold = 1f),
        )
        // The page order on screen comes from reverseLayout alone, not from the app's locale.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            if (mode == ComicReadingMode.PAGED_VERTICAL || mode == ComicReadingMode.WEBTOON) {
                VerticalPager(
                    state = state.pager,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = state.userScrollEnabled,
                    flingBehavior = fling,
                    beyondViewportPageCount = 1,
                ) { pageContent(it) }
            } else {
                HorizontalPager(
                    state = state.pager,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = state.userScrollEnabled,
                    flingBehavior = fling,
                    reverseLayout = rightToLeft,
                    beyondViewportPageCount = 1,
                    // A screen's content changes when pages are paired differently.
                    key = { screen -> state.pageOf(screen) * 2 + state.pagesOn(screen).size - 1 },
                ) { pageContent(it) }
            }
        }
    }
}

/** The request a page is shown with; preloading builds the same one so the memory cache hits. */
internal fun comicPageRequest(context: Context, ref: ComicPageRef, decodeSize: PageSize): ImageRequest.Builder =
    ImageRequest.Builder(context)
        .data(ref)
        .size(decodeSize.width, decodeSize.height)
        .maxBitmapSize(Size(COMIC_MAX_BITMAP_SIDE, COMIC_MAX_BITMAP_SIDE))

@Composable
private fun ComicPagedPreloader(
    context: Context,
    source: ComicSource,
    sizes: List<PageSize?>,
    viewport: PageSize,
    scaleType: ComicScaleType,
    state: ComicPagedState,
    settledScreen: Int,
    spreads: List<ComicSpread>?,
    images: ComicImageLoader,
    sourceKey: String,
) {
    val pages = source.pages
    val scope = rememberCoroutineScope()
    val preloads = rememberComicRenderPreloads(sourceKey)
    LaunchedEffect(settledScreen, spreads, viewport, scaleType, sizes, sourceKey) {
        val wanted = LinkedHashMap<String, () -> Job>()
        // Screens ahead and behind (§5.4: counted in spreads in double-page mode).
        for (screen in comicPreloadWindow(settledScreen, spreads?.size ?: pages.size)) {
            val onScreen = state.pagesOn(screen)
            if (onScreen.size == 2) {
                for (index in onScreen) {
                    val decodeSize = comicSpreadDecodeSize(sizes.getOrNull(index), viewport)
                    wanted["page:$index:${decodeSize.width}x${decodeSize.height}"] = {
                        images.imageLoader.enqueue(comicPageRequest(context, ComicPageRef(sourceKey, pages[index]), decodeSize).build()).job
                    }
                }
                continue
            }
            val index = onScreen.first()
            val page = pages[index]
            val size = sizes.getOrNull(index)
            if (size != null && isLargeComicPage(size, viewport)) {
                // Tiled pages read from the extracted file; extracting is the slow part.
                wanted["file:$index"] = {
                    scope.launch {
                        try {
                            source.file(page)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Shown (with retry) when the page itself is opened.
                        }
                    }
                }
            } else {
                val decodeSize = comicDecodeSize(size, viewport, scaleType)
                wanted["page:$index:${decodeSize.width}x${decodeSize.height}"] = {
                    images.imageLoader.enqueue(comicPageRequest(context, ComicPageRef(sourceKey, page), decodeSize).build()).job
                }
            }
        }
        preloads.update(wanted)
    }
}

@Composable
private fun ComicPagedPage(
    page: ComicPage,
    size: PageSize?,
    viewport: PageSize,
    scaleType: ComicScaleType,
    zoomStart: ComicZoomStart,
    rightToLeft: Boolean,
    background: Color,
    source: ComicSource,
    images: ComicImageLoader,
    sourceKey: String,
    isCurrent: Boolean,
    onTap: (Offset) -> Unit,
    onZoomChange: (Boolean) -> Unit,
    onZoomControl: (control: suspend (Boolean) -> Unit, attach: Boolean) -> Unit,
) {
    var attempt by remember(page.name) { mutableIntStateOf(0) }
    key(attempt) {
        var failed by remember { mutableStateOf(false) }
        val context = LocalContext.current
        val large = size != null && isLargeComicPage(size, viewport)

        // Large pages: the extracted file, so telephoto can sub-sample it (it only tiles files,
        // content URIs, assets and Coil disk-cache entries, not data from a custom fetcher).
        val file by produceState<File?>(null, page, large, sourceKey) {
            if (large) {
                value = try {
                    source.file(page)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                    null
                }
            }
        }
        val decodeSize = comicDecodeSize(size, viewport, scaleType)
        val request = remember(large, file, decodeSize, sourceKey, page) {
            val builder = if (large) {
                file?.let { ImageRequest.Builder(context).data(it).maxBitmapSize(Size(COMIC_MAX_BITMAP_SIDE, COMIC_MAX_BITMAP_SIDE)) }
            } else {
                comicPageRequest(context, ComicPageRef(sourceKey, page), decodeSize)
            }
            builder?.listener(onError = { _, _ -> failed = true })?.build()
        }

        if (failed) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = onTap) },
                contentAlignment = Alignment.Center,
            ) {
                ComicImageError(name = page.name, background = background, onRetry = { attempt++ })
            }
        } else if (request != null) {
            ComicPagedZoomableImage(
                request = request,
                size = size,
                viewport = viewport,
                scaleType = scaleType,
                zoomStart = zoomStart,
                rightToLeft = rightToLeft,
                images = images,
                isCurrent = isCurrent,
                onTap = onTap,
                onZoomChange = onZoomChange,
                onZoomControl = onZoomControl,
            )
        }
    }
}

@Composable
private fun ComicPagedZoomableImage(
    request: ImageRequest,
    size: PageSize?,
    viewport: PageSize,
    scaleType: ComicScaleType,
    zoomStart: ComicZoomStart,
    rightToLeft: Boolean,
    images: ComicImageLoader,
    isCurrent: Boolean,
    onTap: (Offset) -> Unit,
    onZoomChange: (Boolean) -> Unit,
    onZoomControl: (control: suspend (Boolean) -> Unit, attach: Boolean) -> Unit,
) {
    val zoomableState = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = COMIC_MAX_ZOOM))
    val imageState = rememberZoomableImageState(zoomableState)
    ComicZoomTracking(zoomableState, isCurrent, viewport, onZoomChange, onZoomControl)

    val bias = size?.let {
        val fit = comicFitScale(scaleType, it, viewport)
        comicStartBias(it.width * fit.x, it.height * fit.y, viewport, zoomStart, rightToLeft)
    } ?: ComicBias(0f, 0f)

    ZoomableAsyncImage(
        model = request,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        state = imageState,
        imageLoader = images.imageLoader,
        alignment = BiasAbsoluteAlignment(bias.horizontal, bias.vertical),
        contentScale = ComicZoomContentScale(scaleType, size),
        onClick = onTap,
        onDoubleClick = DoubleClickToZoomListener.cycle(maxZoomFactor = COMIC_DOUBLE_TAP_ZOOM),
    )
}

/** Zoom fraction (0 = fitted, 1 = max) above which the page counts as zoomed in. */
private const val ZOOMED_FRACTION = 0.01f

/**
 * Reports the zoom of the screen on screen and hands the menu's zoom button to it; screens that
 * are turned away are reset to their fitted size.
 */
@Composable
private fun ComicZoomTracking(
    zoomableState: ZoomableState,
    isCurrent: Boolean,
    viewport: PageSize,
    onZoomChange: (Boolean) -> Unit,
    onZoomControl: (control: suspend (Boolean) -> Unit, attach: Boolean) -> Unit,
) {
    LaunchedEffect(isCurrent) {
        if (isCurrent) {
            snapshotFlow { (zoomableState.zoomFraction ?: 0f) > ZOOMED_FRACTION }
                .distinctUntilChanged()
                .collect(onZoomChange)
        } else {
            zoomableState.resetZoom(animationSpec = snap())
        }
    }
    // The menu's zoom button acts on the current page only.
    DisposableEffect(isCurrent, zoomableState, viewport) {
        val control: suspend (Boolean) -> Unit = { zoomIn ->
            if (zoomIn) {
                zoomableState.zoomTo(COMIC_DOUBLE_TAP_ZOOM, centroid = Offset(viewport.width / 2f, viewport.height / 2f))
            } else {
                zoomableState.resetZoom()
            }
        }
        if (isCurrent) onZoomControl(control, true)
        onDispose { if (isCurrent) onZoomControl(control, false) }
    }
}

/**
 * Two pages side by side (§6). [pages] are in reading order; right to left shows the second on
 * the left. Each page is fitted into its half of the screen and pushed against the middle; both
 * zoom and pan together. Pages are decoded at their half-screen size (no tiling), so a deep zoom
 * is softer than on a single page.
 */
@Composable
private fun ComicPagedSpread(
    pages: List<Int>,
    source: ComicSource,
    sizes: List<PageSize?>,
    viewport: PageSize,
    rightToLeft: Boolean,
    background: Color,
    images: ComicImageLoader,
    sourceKey: String,
    isCurrent: Boolean,
    onTap: (Offset) -> Unit,
    onZoomChange: (Boolean) -> Unit,
    onZoomControl: (control: suspend (Boolean) -> Unit, attach: Boolean) -> Unit,
) {
    val zoomableState = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = COMIC_MAX_ZOOM))
    SideEffect { zoomableState.setContentLocation(ZoomableContentLocation.SameAsLayoutBounds) }
    ComicZoomTracking(zoomableState, isCurrent, viewport, onZoomChange, onZoomControl)
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxSize()
            .zoomable(
                state = zoomableState,
                onClick = onTap,
                onDoubleClick = DoubleClickToZoomListener.cycle(maxZoomFactor = COMIC_DOUBLE_TAP_ZOOM),
            ),
    ) {
        val leftToRight = if (rightToLeft) pages.reversed() else pages
        leftToRight.forEachIndexed { slot, index ->
            val page = source.pages[index]
            var attempt by remember(page.name) { mutableIntStateOf(0) }
            Box(
                Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = if (slot == 0) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                key(attempt) {
                    var failed by remember { mutableStateOf(false) }
                    val decodeSize = comicSpreadDecodeSize(sizes.getOrNull(index), viewport)
                    val request = remember(decodeSize, sourceKey, page) {
                        comicPageRequest(context, ComicPageRef(sourceKey, page), decodeSize)
                            .listener(onError = { _, _ -> failed = true })
                            .build()
                    }
                    if (failed) {
                        ComicImageError(name = page.name, background = background, onRetry = { attempt++ })
                    } else {
                        AsyncImage(
                            model = request,
                            contentDescription = null,
                            imageLoader = images.imageLoader,
                            contentScale = ContentScale.Fit,
                            alignment = if (slot == 0) Alignment.CenterEnd else Alignment.CenterStart,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

