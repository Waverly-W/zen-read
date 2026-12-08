/*
 * The WebView lifecycle here (wait for onPageFinished, abort on a main-frame error or a gone
 * renderer, then stopLoading / reset the client / destroy) is ported from Twine's
 * AndroidReadabilityRunner, Copyright 2026 Sasikanth Miriyampalli, GPL-3.0:
 * https://github.com/msasikanth/twine/blob/021e71082679b775a7f59202a9879de1a6e03ff7/shared/src/androidMain/kotlin/dev/sasikanth/rss/reader/reader/readability/ReadabilityRunner.kt
 * Changed for Zen Read: the page itself is loaded (sanitized, network blocked) instead of a shell
 * page, results come back through evaluateJavascript instead of a JavascriptInterface, and one
 * WebView is created per call instead of pooled.
 */
package com.zenread.data.feeds.extract

import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.zenread.reader.engine.ReaderWebViewFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Extracts the article of a web page with Mozilla Readability.js (assets/readability/, unmodified)
 * in an offscreen WebView (docs/feeds.md §7).
 *
 * The page is first made inert by [HtmlSanitizer] and reshaped where Readability misreads it
 * ([ReadabilityPrep]), then loaded with `loadDataWithBaseURL(url, …)`
 * and `blockNetworkLoads`, so nothing of the page runs and nothing is requested; relative links
 * still resolve against the page URL. JavaScript stays on only to run the injected Readability.
 * Each call gets a fresh WebView that is destroyed afterwards; calls are serialised.
 */
@Singleton
class ArticleExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val factory: ReaderWebViewFactory,
    private val fetcher: ArticleFetcher,
) {
    private val mutex = Mutex()
    private var scripts: Scripts? = null

    /** Whether this device's WebView can run extraction at all. */
    val isSupported: Boolean get() = factory.isSupported

    /**
     * Downloads [url] and extracts it. Null when Readability finds no article.
     * Throws [ArticleFetchException] or [ArticleExtractionException].
     */
    suspend fun extract(url: String): ExtractedArticle? {
        val page = fetcher.fetch(url)
        return extract(page.url, page.html)
    }

    /**
     * Runs `new Readability(document.cloneNode(true)).parse()` on [html], with [url] as the page
     * address (the final one after redirects). Null when Readability finds no article.
     * Throws [ArticleExtractionException] when the WebView is unavailable, times out (20 s) or crashes.
     */
    suspend fun extract(url: String, html: String): ExtractedArticle? {
        val raw = runInPage(url, html, PARSE_SCRIPT) ?: throw ArticleExtractionException("Readability returned no result")
        val json = JSON.decodeFromString<String>(raw).let { JSON.parseToJsonElement(it).jsonObject }
        json["error"]?.jsonPrimitive?.contentOrNull?.let { throw ArticleExtractionException("Readability failed: $it") }
        val article = json["article"] as? JsonObject ?: return null
        return article.toArticle()
    }

    /** Readability's quick check (`isProbablyReaderable`) of whether [html] looks like an article. */
    suspend fun isProbablyReaderable(url: String, html: String): Boolean =
        runInPage(url, html, READERABLE_SCRIPT) == "true"

    /** Returns the raw `evaluateJavascript` result of [script] (JSON-encoded) on the sanitized page. */
    private suspend fun runInPage(url: String, html: String, script: String): String? {
        if (!factory.isSupported) {
            throw ArticleExtractionException("The system WebView is missing or too old to extract web articles")
        }
        val sanitized = withContext(Dispatchers.Default) { HtmlSanitizer.sanitize(html, url, ReadabilityPrep::prepare) }
        val scripts = loadScripts()
        return mutex.withLock {
            withContext(Dispatchers.Main) {
                try {
                    withTimeout(TIMEOUT_MS) { evaluateInWebView(url, sanitized, scripts, script) }
                } catch (e: TimeoutCancellationException) {
                    throw ArticleExtractionException("Extraction timed out after ${TIMEOUT_MS / 1000} s", e)
                }
            }
        }
    }

    private suspend fun evaluateInWebView(url: String, html: String, scripts: Scripts, script: String): String? {
        val loaded = CompletableDeferred<Unit>()
        val webView = factory.create(context) {
            loaded.completeExceptionally(ArticleExtractionException("WebView renderer crashed"))
        }
        try {
            webView.settings.apply {
                blockNetworkLoads = true
                blockNetworkImage = true
                loadsImagesAutomatically = false
                domStorageEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
            }
            webView.webViewClient = ExtractionClient(loaded)
            webView.loadDataWithBaseURL(url, html, "text/html", "utf-8", null)
            loaded.await()
            check(webView.evaluate(scripts.readability + "\n;" + scripts.readerable + "\n;typeof Readability") == "\"function\"") {
                "Readability.js did not load"
            }
            return webView.evaluate(script).takeUnless { it == "null" }
        } catch (e: IllegalStateException) {
            throw ArticleExtractionException(e.message ?: "Readability.js did not load", e)
        } finally {
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            webView.destroy()
        }
    }

    private suspend fun loadScripts(): Scripts = scripts ?: withContext(Dispatchers.IO) {
        fun asset(name: String) = context.assets.open("readability/$name").bufferedReader().use { it.readText() }
        Scripts(asset("Readability.js"), asset("Readability-readerable.js")).also { scripts = it }
    }

    private class Scripts(val readability: String, val readerable: String)

    /** Blocks navigation and subresources; reports load completion and failures. */
    private class ExtractionClient(private val loaded: CompletableDeferred<Unit>) : WebViewClient() {
        // A fresh WebView has loaded nothing before, so the first finish is our page.
        override fun onPageFinished(view: WebView, url: String?) {
            loaded.complete(Unit)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) {
                loaded.completeExceptionally(ArticleExtractionException("Page failed to load: ${error.description}"))
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        // blockNetworkLoads already stops http(s); this also covers schemes it does not.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (request.isForMainFrame) null else BLOCKED()

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            loaded.completeExceptionally(ArticleExtractionException("WebView renderer crashed"))
            return true
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L

        val JSON = Json { ignoreUnknownKeys = true }

        @Suppress("FunctionName")
        fun BLOCKED() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /**
         * Returns a JSON string (so `evaluateJavascript` hands back a JSON-encoded string that
         * must be decoded twice): `{"article": …}` or `{"error": "…"}`.
         */
        val PARSE_SCRIPT = """
            (function () {
              try {
                return JSON.stringify({ article: new Readability(document.cloneNode(true)).parse() })
              } catch (e) {
                return JSON.stringify({ error: String(e && e.stack || e) })
              }
            })()
        """.trimIndent()

        val READERABLE_SCRIPT = """
            (function () {
              try { return isProbablyReaderable(document) === true } catch (e) { return false }
            })()
        """.trimIndent()

        fun JsonObject.string(key: String): String? =
            (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        fun JsonObject.toArticle(): ExtractedArticle? {
            val content = string("content") ?: return null
            val text = (get("textContent") as? JsonPrimitive)?.contentOrNull.orEmpty()
            return ExtractedArticle(
                title = string("title"),
                byline = string("byline"),
                contentHtml = content,
                textContent = text,
                excerpt = string("excerpt"),
                siteName = string("siteName"),
                publishedTime = string("publishedTime"),
                lang = string("lang"),
                length = (get("length") as? JsonPrimitive)?.intOrNull ?: text.length,
            )
        }
    }
}

/** Runs [script] and returns its JSON-encoded result (`"null"` for undefined). Same as BookTextExtractor. */
private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { cont ->
    evaluateJavascript(script) { value ->
        if (cont.isActive) cont.resume(value ?: "null")
    }
}
