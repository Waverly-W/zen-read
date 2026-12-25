package com.zenread.feature.reader.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.feature.reader.R
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen viewer for an image tapped in the text: pinch or double-tap to zoom, swipe to the
 * book's other images, save a copy. Starts with the tapped image alone; once foliate-js has
 * listed the book's images ([ReaderController.imageGallery]), the others load as they come into
 * view.
 */
@Composable
internal fun ImageViewer(
    click: ReaderEvent.ImageClick,
    controller: ReaderController?,
    onDismiss: () -> Unit,
) {
    var gallery by remember(click) { mutableStateOf<ReaderController.ImageGallery?>(null) }
    LaunchedEffect(click, controller) {
        gallery = runCatching { controller?.imageGallery(click.token) }.getOrNull()
    }
    DisposableEffect(click, controller) {
        onDispose { controller?.closeImageGallery(click.token) }
    }
    // Images already fetched from the page, by gallery index; only those around the current one,
    // since each is the whole picture as text and a comic-like book has hundreds.
    val loaded = remember(click) { mutableStateMapOf<Int, String>() }
    var chromeVisible by remember { mutableStateOf(true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val current = gallery
            // Rebuilt once the gallery is known, so the pager opens on the tapped image.
            key(current) {
                val pager = rememberPagerState(initialPage = current?.initialIndex ?: 0) { current?.count ?: 1 }
                LaunchedEffect(pager) {
                    snapshotFlow { pager.settledPage }.collect { page ->
                        loaded.keys.filter { abs(it - page) > KEPT_AROUND }.forEach(loaded::remove)
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                    val dataUrl = when {
                        current == null || page == current.initialIndex -> click.dataUrl
                        else -> loaded[page]
                    }
                    if (dataUrl == null && current != null && controller != null) {
                        LaunchedEffect(page) {
                            runCatching { controller.galleryImage(click.token, page) }.getOrNull()
                                ?.let { loaded[page] = it }
                        }
                    }
                    ZoomableImage(dataUrl, onTap = { chromeVisible = !chromeVisible })
                }
                ViewerChrome(
                    visible = chromeVisible,
                    position = current?.let { pager.currentPage + 1 to it.count },
                    dataUrl = if (current == null || pager.currentPage == current.initialIndex) {
                        click.dataUrl
                    } else {
                        loaded[pager.currentPage]
                    },
                    onClose = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun ViewerChrome(
    visible: Boolean,
    position: Pair<Int, Int>?,
    dataUrl: String?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Decoding a large picture takes long enough to be felt when swiping, so not in composition.
    val image by produceState<DataUrl?>(null, dataUrl) {
        value = null
        value = dataUrl?.let { withContext(Dispatchers.Default) { DataUrl.parse(it) } }
    }
    val saver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(image?.mimeType ?: "image/*"),
    ) { uri ->
        val bytes = image?.bytes
        if (uri == null || bytes == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null
                }.getOrDefault(false)
            }
            Toast.makeText(
                context,
                if (saved) R.string.reader_image_saved else R.string.reader_image_save_failed,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val buttonColors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
    AnimatedVisibility(visible = visible, enter = ZenMotion.appear, exit = ZenMotion.disappear) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.4f))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onClose, colors = buttonColors) {
                Icon(Icons.Rounded.Close, stringResource(R.string.reader_image_close))
            }
            Text(
                text = position?.let { (index, count) ->
                    stringResource(R.string.reader_image_position, index, count)
                }.orEmpty(),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            IconButton(
                onClick = { image?.let { saver.launch("image.${it.extension}") } },
                enabled = image != null,
                colors = buttonColors,
            ) {
                Icon(Icons.Rounded.Download, stringResource(R.string.reader_image_save))
            }
        }
    }
}

@Composable
private fun ZoomableImage(dataUrl: String?, onTap: () -> Unit) {
    val bitmap by produceState<DecodeResult>(DecodeResult.Loading, dataUrl) {
        value = if (dataUrl == null) {
            DecodeResult.Loading
        } else {
            withContext(Dispatchers.Default) { decode(dataUrl) }?.let(DecodeResult::Done) ?: DecodeResult.Failed
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(value: Offset, scale: Float): Offset {
        val maxX = size.width * (scale - 1) / 2
        val maxY = size.height * (scale - 1) / 2
        return Offset(value.x.coerceIn(-maxX, maxX), value.y.coerceIn(-maxY, maxY))
    }
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    var zooming by remember { mutableStateOf<Job?>(null) }
    // A double tap zooms smoothly; fingers on the picture take over at once.
    fun zoomTo(target: Float, at: Offset) {
        zooming?.cancel()
        val fromScale = scale
        val fromOffset = offset
        zooming = scope.launch {
            animate(0f, 1f, animationSpec = motion.slowEffectsSpec()) { f, _ ->
                scale = lerp(fromScale, target, f)
                offset = lerp(fromOffset, at, f)
            }
        }
    }
    val transform = rememberTransformableState { zoom, pan, _ ->
        zooming?.cancel()
        scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        offset = clamp(offset + pan, scale)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerTaps(
                onTap = onTap,
                onDoubleTap = { at ->
                    if (scale > 1f) {
                        zoomTo(1f, Offset.Zero)
                    } else {
                        // Zoom towards the tapped point.
                        val center = Offset(size.width / 2f, size.height / 2f)
                        zoomTo(DOUBLE_TAP_SCALE, clamp((center - at) * (DOUBLE_TAP_SCALE - 1), DOUBLE_TAP_SCALE))
                    }
                },
            )
            // Panning only while zoomed in, so a swipe at normal size goes to the pager.
            .transformable(transform, canPan = { scale > 1f }),
    ) {
        when (val result = bitmap) {
            DecodeResult.Loading -> LoadingIndicator()
            DecodeResult.Failed -> Icon(
                Icons.Rounded.BrokenImage,
                stringResource(R.string.reader_image_failed),
                tint = Color.White.copy(alpha = 0.6f),
            )
            is DecodeResult.Done -> Image(
                bitmap = result.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }
    }
}

private fun Modifier.pointerTaps(onTap: () -> Unit, onDoubleTap: (Offset) -> Unit) =
    pointerInput(Unit) { detectTapGestures(onTap = { onTap() }, onDoubleTap = onDoubleTap) }

private sealed interface DecodeResult {
    data object Loading : DecodeResult
    data object Failed : DecodeResult
    data class Done(val bitmap: Bitmap) : DecodeResult
}

/** Decodes a `data:` image, scaled down so neither side exceeds [MAX_SIDE] pixels. */
private fun decode(dataUrl: String): Bitmap? {
    val bytes = DataUrl.parse(dataUrl)?.bytes ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val MAX_SIDE = 4096

/** Fetched images kept on each side of the current one; at least what the pager composes ahead. */
private const val KEPT_AROUND = 3
