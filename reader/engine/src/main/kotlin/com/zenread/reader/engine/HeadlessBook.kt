package com.zenread.reader.engine

import android.content.Context
import android.view.View
import android.webkit.WebView
import com.zenread.core.model.BookFormat
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

class HeadlessBookException(message: String) : Exception(message)

/**
 * Opens a book with foliate-js in an offscreen WebView that is never shown, for work that needs
 * the parsed book but not a rendered page: full-text extraction for the AI index, converting a
 * book for export. The page is the normal reader page; once `reader.view.book` is ready,
 * [Session.install] adds host-only helpers and [Session.call] runs them.
 *
 * Helpers return their results through the bridge (`evaluateJavascript` cannot await promises):
 * they call `window.flutter_inappwebview.callHandler('<resultHandler>', {key, ...})`, and the
 * call waiting on that key gets the object.
 */
@Singleton
class HeadlessBook @Inject constructor(
    @ApplicationContext private val context: Context,
    private val factory: ReaderWebViewFactory,
    private val files: BookFileRegistry,
) {
    interface Session {
        /** Runs [script] and returns its JSON-encoded result (`"null"` for promises / undefined). */
        suspend fun evaluate(script: String): String

        /** Runs [script], which must eventually send a result with this [key], and returns it. */
        suspend fun call(key: String, script: String, timeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS): JsonObject
    }

    /**
     * Opens [file] and runs [block] on the main thread with the book loaded; the WebView is
     * destroyed afterwards. [resultHandler] is the bridge name the helpers send results to.
     */
    suspend fun <T> open(
        file: File,
        format: BookFormat,
        resultHandler: String,
        block: suspend Session.() -> T,
    ): T = withContext(Dispatchers.Main) {
        if (!factory.isSupported) throw HeadlessBookException("System WebView is too old")
        if (!file.exists()) throw HeadlessBookException("The book file is missing")
        val scope = MainScope()
        var loadError: String? = null
        val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
        val registration = files.register(file, format.primaryExtension)
        val webView = factory.create(context) { loadError = "Reader process crashed" }
        try {
            ReaderBridge(scope) { name, args ->
                val payload = args.firstOrNull() as? JsonObject
                when (name) {
                    "onReaderLoadError" -> loadError = "Unreadable book"
                    resultHandler -> payload?.get("key")?.jsonPrimitive?.contentOrNull?.let { key ->
                        pending.remove(key)?.complete(payload)
                    }
                }
                null
            }.install(webView)
            // Never attached to a window: give it a size so layout-dependent code runs.
            webView.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            webView.layout(0, 0, 1080, 1920)
            webView.loadUrl(
                ReaderOrigin.readerUrl(
                    bookUrl = registration.url,
                    initialCfi = null,
                    style = ReaderStyle.build(ReaderSettings(), ReadingTheme.PAPER, locale = "en"),
                    importing = false,
                ),
            )

            // Only the parsed book is needed, not a rendered page: poll for it.
            withTimeout(LOAD_TIMEOUT_MS) {
                while (webView.evaluate("!!(globalThis.reader && reader.view && reader.view.book && reader.view.book.sections)") != "true") {
                    loadError?.let { throw HeadlessBookException(it) }
                    delay(250)
                }
            }

            val session = object : Session {
                override suspend fun evaluate(script: String): String = webView.evaluate(script)

                override suspend fun call(key: String, script: String, timeoutMs: Long): JsonObject {
                    val deferred = CompletableDeferred<JsonObject>()
                    pending[key] = deferred
                    webView.evaluate(script)
                    return withTimeout(timeoutMs) { deferred.await() }
                }
            }
            session.block()
        } finally {
            pending.values.forEach { it.cancel() }
            scope.cancel()
            webView.destroy()
            files.unregister(registration)
        }
    }

    private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript("(function(){ try { return ($script) } catch (e) { return null } })()") { value ->
            if (cont.isActive) cont.resume(value ?: "null")
        }
    }

    companion object {
        const val DEFAULT_CALL_TIMEOUT_MS = 60_000L
        private const val LOAD_TIMEOUT_MS = 90_000L
    }
}
