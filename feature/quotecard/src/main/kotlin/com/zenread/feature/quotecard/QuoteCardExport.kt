package com.zenread.feature.quotecard

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** PNG encoding, sharing and saving of rendered cards. All of it works offline. */
internal object QuoteCardExport {
    private const val MIME = "image/png"
    private const val GALLERY_FOLDER = "ZenRead"

    suspend fun encodePng(image: ImageBitmap): ByteArray = withContext(Dispatchers.Default) {
        var bitmap = image.asAndroidBitmap()
        // Layer snapshots may be hardware bitmaps; copy to a software one before compressing.
        if (bitmap.config == Bitmap.Config.HARDWARE) bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }

    /** Writes the card to `cacheDir/quotes/` and opens the system share sheet. */
    suspend fun share(context: Context, png: ByteArray, chooserTitle: String) {
        val file = withContext(Dispatchers.IO) {
            QuoteCardFiles.newCardFile(context.cacheDir.resolve(QuoteCardFiles.DIR), System.currentTimeMillis())
                .also { it.writeBytes(png) }
        }
        val uri = FileProvider.getUriForFile(context, QuoteCardFileProvider.authority(context.packageName), file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, chooserTitle))
    }

    /** API 29+: adds the card to `Pictures/ZenRead` through MediaStore; needs no permission. */
    @RequiresApi(Build.VERSION_CODES.Q)
    suspend fun saveToGallery(context: Context, png: ByteArray, displayName: String): Boolean =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, MIME)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$GALLERY_FOLDER")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return@withContext false
            runCatching {
                resolver.openOutputStream(uri)?.use { it.write(png) } ?: error("no stream")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }.onFailure {
                runCatching { resolver.delete(uri, null, null) }
            }.isSuccess
        }

    /** API 26–28: writes to a document the user picked with `CreateDocument`; no permission needed. */
    suspend fun writeTo(context: Context, uri: Uri, png: ByteArray): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(png) } ?: error("no stream")
        }.isSuccess
    }
}
