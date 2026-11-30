package com.zenread.data.library.transfer

import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import com.zenread.core.common.ApplicationScope
import com.zenread.core.common.IoDispatcher
import com.zenread.data.library.BookImporter
import com.zenread.data.library.ImportOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.InetAddress
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/**
 * Builds [TransferServer]s that hand received files to [BookImporter]. Each file is imported
 * in the application scope, so closing the transfer screen right after an upload does not
 * cancel its import; the temporary copy is deleted when the import ends.
 */
class WifiTransferServers @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val importer: BookImporter,
    @param:ApplicationScope private val appScope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val tempDir get() = File(context.cacheDir, "wifi-transfer")

    /** Creates a server on [address] (not started yet). */
    suspend fun create(address: InetAddress, token: String, onItem: (TransferItem) -> Unit): TransferServer {
        val page = withContext(io) {
            removeStaleUploads()
            val template = context.assets.open(TransferPage.ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) }
            TransferPage.render(template)
        }
        return TransferServer(
            bindAddress = address,
            token = token,
            page = page,
            tempDir = tempDir,
            handler = { received ->
                appScope.async {
                    try {
                        importer.import(listOf(Uri.fromFile(received.file))).single().toResult()
                    } finally {
                        withContext(io) { received.discard() }
                    }
                }.await()
            },
            freeBytes = ::allocatableBytes,
            onItem = onItem,
            dispatcher = io,
        )
    }

    /** Free space for the upload and the importer's copy; cached data the system can clear counts. */
    private fun allocatableBytes(): Long {
        val storage = context.getSystemService(StorageManager::class.java)
        return try {
            storage.getAllocatableBytes(storage.getUuidForPath(context.cacheDir))
        } catch (_: IOException) {
            context.cacheDir.usableSpace
        }
    }

    /** Leftovers of a process that died mid-upload; recent ones may still be importing. */
    private fun removeStaleUploads() {
        val cutoff = System.currentTimeMillis() - STALE_AFTER_MS
        tempDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    private fun ImportOutcome.toResult(): UploadResult = when (this) {
        is ImportOutcome.Imported -> UploadResult(TransferStatus.IMPORTED)
        is ImportOutcome.Duplicate -> UploadResult(TransferStatus.DUPLICATE)
        is ImportOutcome.Unsupported -> UploadResult(TransferStatus.UNSUPPORTED)
        is ImportOutcome.Failed -> UploadResult(TransferStatus.FAILED, reason.take(200))
    }

    private companion object {
        const val STALE_AFTER_MS = 60 * 60 * 1000L
    }
}
