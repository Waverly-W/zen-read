package com.zenread.reader.engine

import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.JavaScriptReplyProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * JS ↔ Kotlin bridge that impersonates flutter_inappwebview's `callHandler`, so the
 * vendored foliate-js runs unmodified.
 *
 * JS side: `window.flutter_inappwebview.callHandler(name, ...args)` → Promise.
 * Transport: an origin-restricted WebMessageListener (no addJavascriptInterface).
 */
class ReaderBridge(
    private val scope: CoroutineScope,
    private val handler: suspend (name: String, args: JsonArray) -> JsonElement?,
) {
    /** Must run before the first `loadUrl`. Requires [ReaderWebViewFactory.isSupported]. */
    fun install(webView: WebView) {
        check(
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
        ) { "System WebView lacks WEB_MESSAGE_LISTENER / DOCUMENT_START_SCRIPT" }
        val origins = setOf(ReaderOrigin.ORIGIN)
        // Messages can be several MB (gallery images and covers as data: URLs, tables of
        // contents, search hits): they are parsed on a background thread, one at a time in
        // arrival order. Handlers are still started, and replies posted, on the main thread,
        // in that same order.
        val inbox = Channel<Pair<String, JavaScriptReplyProxy>>(Channel.UNLIMITED)
        scope.launch(Dispatchers.Default) {
            for ((data, reply) in inbox) dispatch(data, reply)
        }
        WebViewCompat.addWebMessageListener(webView, OBJECT_NAME, origins) { _, message, _, isMainFrame, reply ->
            if (!isMainFrame) return@addWebMessageListener
            inbox.trySend(message.data.orEmpty() to reply)
        }
        WebViewCompat.addDocumentStartJavaScript(webView, SHIM, origins)
    }

    private fun dispatch(data: String, reply: JavaScriptReplyProxy) {
        val call = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        val id = call["id"]?.jsonPrimitive?.intOrNull ?: return
        val name = call["name"]?.jsonPrimitive?.contentOrNull ?: return
        val args = call["args"]?.jsonArray ?: JsonArray(emptyList())
        Log.v(TAG, "call $name")
        if (name == ReaderController.ASYNC_RESULT) {
            // Results of ReaderController.evaluateAsync: complete them right here, in order
            // (CompletableDeferred is thread-safe; the waiting coroutine resumes on its own thread).
            ReaderController.deliverAsyncResult(args)
            val ack = buildJsonObject { put("id", id); put("result", JsonNull) }.toString()
            scope.launch(Dispatchers.Main) { reply.postMessage(ack) }
            return
        }
        // Launched from this single consumer, so handlers start in arrival order, on the
        // scope's own dispatcher as before.
        scope.launch {
            val response = try {
                val result = handler(name, args) ?: JsonNull
                buildJsonObject { put("id", id); put("result", result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Handler $name failed", e)
                buildJsonObject { put("id", id); put("error", e.message ?: e.javaClass.simpleName) }
            }
            reply.postMessage(response.toString())
        }
    }

    private companion object {
        const val TAG = "ZenReaderBridge"
        const val OBJECT_NAME = "zenBridge"

        // ES5 so it parses on every WebView the bootstrap is willing to report errors on.
        val SHIM = """
            (function () {
              if (window.top !== window || window.flutter_inappwebview || !window.$OBJECT_NAME) return;
              var bridge = window.$OBJECT_NAME, seq = 0, pending = {};
              bridge.addEventListener('message', function (event) {
                var msg = JSON.parse(event.data), p = pending[msg.id];
                if (!p) return;
                delete pending[msg.id];
                if (msg.error !== undefined) p.reject(new Error(msg.error)); else p.resolve(msg.result);
              });
              window.flutter_inappwebview = {
                callHandler: function (name) {
                  var args = Array.prototype.slice.call(arguments, 1), id = ++seq;
                  return new Promise(function (resolve, reject) {
                    pending[id] = { resolve: resolve, reject: reject };
                    bridge.postMessage(JSON.stringify({ id: id, name: name, args: args }));
                  });
                }
              };
              window.dispatchEvent(new Event('flutterInAppWebViewPlatformReady'));
            })();
        """.trimIndent()
    }
}
