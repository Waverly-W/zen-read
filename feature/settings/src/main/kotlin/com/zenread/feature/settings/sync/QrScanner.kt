package com.zenread.feature.settings.sync

import android.util.Size
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

/**
 * The camera's picture. [onText] gets the text of every QR code seen, on a background thread and
 * again for every frame that shows it. Images are only looked at, never kept. The camera
 * permission must have been granted.
 */
@Composable
internal fun QrScanner(onText: (String) -> Unit, onUnavailable: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onText)
    val unavailable by rememberUpdatedState(onUnavailable)
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            // The code has some 60 modules a side; the default 640x480 is tight at arm's length.
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .build()
        try {
            provider = ProcessCameraProvider.awaitInstance(context)
            val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).first(provider::hasCamera)
            preview.setSurfaceProvider { surface = it }
            val decoder = QrDecoder()
            analysis.setAnalyzer(executor) { image -> image.use { frame -> decoder.decode(frame)?.let { found(it) } } }
            provider.bindToLifecycle(owner, camera, preview, analysis)
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No camera, or it is disabled by policy or broken.
            unavailable()
        } finally {
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
    Box(modifier) { surface?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) } }
}

private fun QrDecoder.decode(image: ImageProxy): String? {
    val plane = image.planes[0]
    val luma = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
    return decode(luma, plane.rowStride, image.width, image.height)
}
