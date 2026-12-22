package com.zenread.reader.engine

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real URL entry and ReaderPage handshakes, not pool scheduling or screen/pixel acceptance. */
@RunWith(AndroidJUnit4::class)
class ReaderLegacyEntryTest {
    @Test
    fun coldReaderUrlRendersBody() = runBlocking {
        withReaderPage(standby = false) {
            page.open(readerUrl)
            awaitRenderedBody()
        }
    }

    @Test
    fun standbyReadyThenOpenRendersBody() = runBlocking {
        withReaderPage(standby = true) {
            page.load(STANDBY_URL)
            awaitStandbyHandshake()
            page.open(readerUrl)
            awaitRenderedBody()
            assertStandbyConsumed()
        }
    }

    @Test
    fun standbyOpenBeforeReadyRendersBody() = runBlocking {
        withReaderPage(standby = true) {
            // No suspension/load before open: waiting is necessarily false, so this queues pendingUrl.
            page.open(readerUrl)
            page.load(STANDBY_URL)
            awaitRenderedBody()
            assertStandbyConsumed()
        }
    }

    private suspend fun withReaderPage(standby: Boolean, block: suspend Harness.() -> Unit) {
        withContext(Dispatchers.Main.immediate) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val files = BookFileRegistry()
            val factory = ReaderWebViewFactory(files)
            val provider = WebViewCompat.getCurrentWebViewPackage(context)
            val version = provider?.versionName
            val major = version?.substringBefore('.')?.toIntOrNull()
            val messages = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
            val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            val capabilities = "provider=${provider?.packageName}, version=$version, " +
                "WEB_MESSAGE_LISTENER=$messages, DOCUMENT_START_SCRIPT=$documentStart"
            Log.i(TAG, capabilities)
            // An unsupported/unknown provider is skipped and remains unaccepted, never a pass.
            assumeTrue("UNVERIFIED: WebView >=100 and bridge capabilities required; $capabilities",
                major != null && major >= 100 && factory.isSupported)

            val directory = File(context.cacheDir, "reader-legacy-entry-${UUID.randomUUID()}")
            check(directory.mkdir()) { "Cannot create isolated test cache directory" }
            var registration: BookFileRegistry.Registration? = null
            var page: ReaderPage? = null
            var harness: Harness? = null
            try {
                val file = File(directory, "entry.epub")
                writeEpub(file)
                val registered = files.register(file, "epub")
                registration = registered
                val readerUrl = ReaderOrigin.readerUrl(
                    bookUrl = registered.url,
                    initialCfi = null,
                    style = ReaderStyle.build(ReaderSettings(), ReadingTheme.PAPER, locale = "en"),
                    importing = false,
                )
                val readerPage = ReaderPage(context, factory, standby)
                page = readerPage
                val active = Harness(readerPage, readerUrl)
                harness = active
                // As in HeadlessBook, size the real offscreen WebView before any load.
                readerPage.webView.measure(
                    View.MeasureSpec.makeMeasureSpec(VIEWPORT_WIDTH, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(VIEWPORT_HEIGHT, View.MeasureSpec.EXACTLY),
                )
                readerPage.webView.layout(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
                assertEquals(VIEWPORT_WIDTH, readerPage.webView.width)
                assertEquals(VIEWPORT_HEIGHT, readerPage.webView.height)
                withTimeout(TEST_TIMEOUT_MS) { active.block() }
            } catch (error: TimeoutCancellationException) {
                throw AssertionError("Reader entry timed out; $capabilities; ${harness?.diagnostics()}", error)
            } finally {
                try {
                    page?.destroy()
                } finally {
                    registration?.let(files::unregister)
                    check(directory.deleteRecursively()) { "Cannot remove isolated test cache directory" }
                }
            }
        }
    }

    private class Harness(val page: ReaderPage, val readerUrl: String) {
        private var failure: String? = null
        private var loaded = false
        private var relocated: ReaderEvent.Relocated? = null
        private val barriers = mutableSetOf<String>()
        private val events = ArrayDeque<String>()
        private var stage = "created"
        private var lastProbe = "not evaluated"

        init {
            page.connect(onRendererGone = { failure = "Renderer gone" }) { name, args ->
                events.addLast(name)
                if (events.size > 20) events.removeFirst()
                if (name == BARRIER_HANDLER) {
                    args.firstOrNull()?.jsonPrimitive?.contentOrNull?.let(barriers::add)
                } else {
                    try {
                        when (val event = ReaderEvent.parse(name, args)) {
                            is ReaderEvent.LoadEnd -> loaded = true
                            is ReaderEvent.LoadError -> failure = "Reader load error: ${event.name}"
                            is ReaderEvent.Relocated -> relocated = event
                            else -> Unit
                        }
                    } catch (error: Exception) {
                        failure = "Invalid reader event $name: $error"
                    }
                }
                null
            }
        }

        suspend fun awaitStandbyHandshake() {
            awaitCondition("standby JS function") {
                evaluate("typeof window.zenOpenBook === 'function'").jsonPrimitive.booleanOrNull == true
            }
            val token = UUID.randomUUID().toString()
            // book.js synchronously sends onReaderStandby after defining zenOpenBook. This
            // later message traverses the same ordered bridge: its handler starts only after
            // ReaderPage has consumed the real standby message and set waiting=true.
            // Never synthesize onReaderStandby or replace the production bridge.
            evaluate("(function () { window.flutter_inappwebview.callHandler(" +
                "${JsonPrimitive(BARRIER_HANDLER)}, ${JsonPrimitive(token)}); return true; })()")
            awaitCondition("native standby barrier") { token in barriers }
        }

        suspend fun awaitRenderedBody() {
            awaitCondition("LoadEnd + CFI + laid-out body") {
                val snapshot = evaluate(BODY_PROBE).jsonObject
                lastProbe = snapshot.toString()
                snapshot["probeError"]?.jsonPrimitive?.contentOrNull?.let {
                    throw AssertionError("Body probe failed: $it; ${diagnostics()}")
                }
                val location = relocated
                loaded && location != null &&
                    location.cfi.startsWith("epubcfi(") && location.cfi.endsWith(")") &&
                    location.cfi.length > "epubcfi()".length &&
                    location.chapterPages > 0 && location.chapterPage in 1..location.chapterPages &&
                    location.section in 1..location.sections &&
                    snapshot["cfi"]?.jsonPrimitive?.contentOrNull == location.cfi &&
                    snapshot["bodyFound"]?.jsonPrimitive?.booleanOrNull == true &&
                    snapshot["laidOut"]?.jsonPrimitive?.booleanOrNull == true &&
                    snapshot["viewport"]?.jsonPrimitive?.booleanOrNull == true
            }
            assertEquals("Reader must retain the actual URL entry", readerUrl, page.webView.url)
            checkHealthy()
        }

        suspend fun assertStandbyConsumed() {
            assertTrue("Standby open must consume its one-shot function",
                evaluate("typeof window.zenOpenBook === 'undefined'").jsonPrimitive.booleanOrNull == true)
            assertEquals("Standby must replace its URL in the same document, not cold-navigate",
                1, page.webView.copyBackForwardList().size)
            checkHealthy()
        }

        private suspend fun awaitCondition(description: String, condition: suspend () -> Boolean) {
            stage = description
            while (true) {
                checkHealthy()
                val complete = condition()
                checkHealthy()
                if (complete) return
                nextFrame()
            }
        }

        private fun checkHealthy() {
            failure?.let { throw AssertionError("$it; ${diagnostics()}") }
        }

        private suspend fun evaluate(expression: String): JsonElement {
            val value = withTimeout(JS_TIMEOUT_MS) {
                suspendCancellableCoroutine<String> { continuation ->
                    page.webView.evaluateJavascript(expression) { result ->
                        if (continuation.isActive) continuation.resume(result ?: "null")
                    }
                }
            }
            return Json.parseToJsonElement(value)
        }

        private suspend fun nextFrame() = suspendCancellableCoroutine<Unit> { continuation ->
            val choreographer = Choreographer.getInstance()
            val callback = Choreographer.FrameCallback {
                if (continuation.isActive) continuation.resume(Unit)
            }
            choreographer.postFrameCallback(callback)
            continuation.invokeOnCancellation {
                Handler(Looper.getMainLooper()).post { choreographer.removeFrameCallback(callback) }
            }
        }

        fun diagnostics(): String = "stage=$stage, failure=$failure, loaded=$loaded, " +
            "location=$relocated, events=$events, lastProbe=$lastProbe"
    }

    private fun writeEpub(file: File) {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="book-id">urn:zenread:test:legacy-entry</dc:identifier>
                    <dc:title>Reader entry fixture</dc:title><dc:language>en</dc:language>
                    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent(),
            "OEBPS/nav.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <head><title>Contents</title></head><body>
                    <nav epub:type="toc"><ol><li><a href="chapter.xhtml">Entry chapter</a></li></ol></nav>
                  </body>
                </html>
            """.trimIndent(),
            "OEBPS/chapter.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" lang="en">
                  <head><title>Entry chapter</title></head>
                  <body><p id="reader-entry-marker">$BODY_MARKER</p><p>A synthetic book for the Android reader entry test.</p></body>
                </html>
            """.trimIndent(),
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                val bytes = content.toByteArray(Charsets.UTF_8)
                val entry = ZipEntry(name).apply {
                    time = 0L
                    if (name == "mimetype") {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(bytes) }.value
                    }
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private companion object {
        const val TAG = "ReaderLegacyEntryTest"
        const val VIEWPORT_WIDTH = 1080
        const val VIEWPORT_HEIGHT = 1920
        const val TEST_TIMEOUT_MS = 90_000L
        const val JS_TIMEOUT_MS = 5_000L
        const val BARRIER_HANDLER = "zenReaderEntryTestBarrier"
        const val BODY_MARKER = "ZEN_READER_ENTRY_BODY_MARKER"
        const val STANDBY_URL = "${ReaderOrigin.ORIGIN}${ReaderOrigin.READER_PATH}index.html?standby=true"

        val BODY_PROBE = """
            (function () {
              try {
                var view = globalThis.reader && globalThis.reader.view;
                var renderer = view && view.renderer;
                var contents = renderer && renderer.getContents ? renderer.getContents() : [];
                var bodyFound = false, laidOut = false;
                for (var i = 0; i < contents.length; i++) {
                  var doc = contents[i].doc;
                  if (!doc || !doc.body) continue;
                  var marker = doc.getElementById('reader-entry-marker');
                  if (!marker || marker.textContent.indexOf('$BODY_MARKER') < 0) continue;
                  bodyFound = doc.body.textContent.indexOf('$BODY_MARKER') >= 0;
                  var win = doc.defaultView;
                  if (!win || win.innerWidth <= 0 || win.innerHeight <= 0) continue;
                  var range = doc.createRange();
                  range.selectNodeContents(marker);
                  var rects = range.getClientRects();
                  for (var j = 0; j < rects.length; j++) {
                    var rect = rects[j];
                    if (rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0 &&
                        rect.left < win.innerWidth && rect.top < win.innerHeight) laidOut = true;
                  }
                }
                return {
                  bodyFound: bodyFound, laidOut: laidOut,
                  viewport: window.innerWidth > 0 && window.innerHeight > 0,
                  cfi: view && view.lastLocation ? view.lastLocation.cfi : ''
                };
              } catch (error) {
                return { probeError: String(error) };
              }
            })()
        """.trimIndent()
    }
}
