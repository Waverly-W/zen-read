package com.zenread.reader.engine

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Keeps one reader page loaded ahead of time, so opening a book skips creating the WebView and
 * loading and compiling the reader scripts (about 1 MB of JS, served without an HTTP cache).
 *
 * The spare page is `index.html?standby=true`: `book.js` loads and then waits, reporting
 * `onReaderStandby`. [ReaderPage.open] hands it the URL the page would otherwise have been
 * loaded with. A page is used for one book only; after a reader closes, the next spare is
 * prepared when the main thread is idle ([prewarmWhenIdle]), never while a book is open.
 *
 * Main thread only.
 */
@Singleton
class ReaderWebViewPool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val factory: ReaderWebViewFactory,
) {
    private var spare: ReaderPage? = null
    private var callbacksRegistered = false

    /** Pages handed out by [acquire] and not destroyed yet. */
    private var inUse = 0

    /**
     * Prepares a spare page if there is none. Cheap when one exists; does nothing where the
     * standby page is not supported (the legacy bundle for WebView < 100 has no standby mode).
     */
    fun prewarm() {
        checkMain()
        // Not while a book is open: it would compete with that book loading, and it is only
        // needed for the next book, after this one closes.
        if (spare != null || inUse > 0 || !supported) return
        registerCallbacks()
        spare = ReaderPage(context, factory, standby = true) { page -> if (spare === page) discardSpare() }
            .also { it.load(STANDBY_URL) }
    }

    /**
     * Prewarms once the main thread is idle, at least [delayMs] from now, so the spare never
     * competes with a screen that is still drawing (app start, the reader's exit transition).
     */
    fun prewarmWhenIdle(delayMs: Long = DEFAULT_IDLE_DELAY_MS) {
        val handler = android.os.Handler(Looper.getMainLooper())
        handler.postDelayed({
            Looper.myQueue().addIdleHandler {
                prewarm()
                false
            }
        }, delayMs)
    }

    /**
     * A page for one book, shown in [activity]: the spare page when one is ready (unless [fresh]),
     * otherwise a new one. The caller destroys it with [ReaderPage.destroy].
     */
    fun acquire(activity: Context, fresh: Boolean = false): ReaderPage {
        checkMain()
        val page = spare?.takeIf { !fresh && it.usable }?.also { spare = null }
            ?: ReaderPage(context, factory, standby = false)
        page.attachTo(activity)
        inUse++
        page.onDestroyed = { inUse-- }
        return page
    }

    /** Drops the spare page, e.g. when memory runs low. */
    fun clear() {
        checkMain()
        discardSpare()
    }

    private fun discardSpare() {
        spare?.destroy()
        spare = null
    }

    private val supported: Boolean by lazy {
        factory.isSupported && (webViewMajorVersion() ?: 0) >= MIN_STANDBY_WEBVIEW
    }

    private fun webViewMajorVersion(): Int? =
        WebViewCompat.getCurrentWebViewPackage(context)?.versionName
            ?.substringBefore('.')?.toIntOrNull()

    private fun registerCallbacks() {
        if (callbacksRegistered) return
        callbacksRegistered = true
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // Keep it across a quick app switch (UI_HIDDEN); let it go once in the background.
                @Suppress("DEPRECATION")
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                ) clear()
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = clear()
        })
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "ReaderWebViewPool is main-thread only" }

    private companion object {
        /** `dist/bundle.js` (older WebViews) is not rebuilt and has no standby mode. */
        const val MIN_STANDBY_WEBVIEW = 100
        const val DEFAULT_IDLE_DELAY_MS = 1_500L
        val STANDBY_URL = "${ReaderOrigin.ORIGIN}${ReaderOrigin.READER_PATH}index.html?standby=true"
    }
}

/**
 * One reader WebView with its [ReaderBridge] installed. The page's calls go to the handler set
 * with [connect]; until then they are only watched for the standby handshake.
 */
class ReaderPage internal constructor(
    appContext: Context,
    factory: ReaderWebViewFactory,
    private val standby: Boolean,
    private val onUnusable: (ReaderPage) -> Unit = {},
) {
    private val contextWrapper = MutableContextWrapper(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handler: (suspend (String, JsonArray) -> JsonElement?)? = null
    private var onRendererGone: (() -> Unit)? = null

    /** The standby page has loaded its scripts and waits for [open]. */
    private var waiting = false

    /** A reader URL [open] received before the standby page was ready. */
    private var pendingUrl: String? = null
    private var failed = false
    private var destroyed = false

    /** Set by the pool for pages it handed out. */
    internal var onDestroyed: () -> Unit = {}

    val webView: WebView = factory.create(contextWrapper) {
        failed = true
        onRendererGone?.invoke() ?: onUnusable(this)
    }

    init {
        ReaderBridge(scope) { name, args ->
            when {
                name == STANDBY_CALL -> {
                    waiting = true
                    pendingUrl?.let { url ->
                        pendingUrl = null
                        startBook(url)
                    }
                    null
                }
                handler != null -> handler!!(name, args)
                else -> {
                    // A standby page that fails before a book is opened in it is not worth keeping.
                    if (name == LOAD_ERROR_CALL) {
                        failed = true
                        onUnusable(this)
                    }
                    null
                }
            }
        }.install(webView)
    }

    internal val usable: Boolean get() = !failed && !destroyed

    internal fun load(url: String) = webView.loadUrl(url)

    internal fun attachTo(activity: Context) {
        contextWrapper.baseContext = activity
    }

    /** Routes the page's calls to [handler] and renderer crashes to [onRendererGone]. */
    fun connect(onRendererGone: () -> Unit, handler: suspend (name: String, args: JsonArray) -> JsonElement?) {
        this.onRendererGone = onRendererGone
        this.handler = handler
    }

    /** Opens [readerUrl] (from [ReaderOrigin.readerUrl]) in this page. */
    fun open(readerUrl: String) {
        when {
            !standby -> webView.loadUrl(readerUrl)
            waiting -> startBook(readerUrl)
            else -> pendingUrl = readerUrl
        }
    }

    private fun startBook(readerUrl: String) {
        waiting = false
        webView.evaluateJavascript("window.zenOpenBook(${JsonPrimitive(readerUrl)})", null)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        handler = null
        onRendererGone = null
        scope.cancel()
        webView.destroy()
        onDestroyed()
    }

    companion object {
        private const val STANDBY_CALL = "onReaderStandby"
        private const val LOAD_ERROR_CALL = "onReaderLoadError"
    }
}
