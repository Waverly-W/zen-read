package com.zenread.data.feeds.extract

import java.io.IOException
import java.nio.charset.Charset
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/**
 * Downloads a web page for [ArticleExtractor] (docs/feeds.md §7). Sends a mobile Chrome
 * User-Agent (WeChat articles only serve their text to it), follows redirects, refuses
 * bodies larger than [maxBytes] and decodes the bytes by BOM → HTTP `charset` →
 * `<meta charset>` → UTF-8.
 */
@Singleton
class ArticleFetcher internal constructor(
    private val client: OkHttpClient,
    private val maxBytes: Long,
) {
    @Inject
    constructor(client: OkHttpClient) : this(client, MAX_BYTES)

    /** Throws [ArticleFetchException] on network errors, non-2xx responses, non-HTML or oversized bodies. */
    suspend fun fetch(url: String): FetchedPage {
        val httpUrl = url.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("Not an http(s) URL: $url")
        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", acceptLanguage())
            .get()
            .build()
        val response = client.newCall(request).await()
        return withContext(Dispatchers.IO) {
            response.use { read(it) }
        }
    }

    private fun read(response: Response): FetchedPage {
        if (!response.isSuccessful) throw ArticleFetchException("HTTP ${response.code}", response.code)
        val body = response.body
        val type = body.contentType()
        if (type != null && !isHtml("${type.type}/${type.subtype}")) {
            throw ArticleFetchException("Not a web page: ${type.type}/${type.subtype}", response.code)
        }
        if (body.contentLength() > maxBytes) throw tooLarge(response.code)
        val buffer = Buffer()
        val source = body.source()
        while (buffer.size <= maxBytes) {
            if (source.read(buffer, 8_192) == -1L) break
        }
        if (buffer.size > maxBytes) throw tooLarge(response.code)
        val bytes = buffer.readByteArray()
        val html = decode(bytes, type?.parameter("charset"))
        return FetchedPage(response.request.url.toString(), html)
    }

    private fun tooLarge(code: Int) = ArticleFetchException("Page is larger than ${maxBytes / 1_048_576} MB", code)

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(ArticleFetchException(e.message ?: "Network error", cause = e))
                }
            },
        )
    }

    internal companion object {
        const val MAX_BYTES = 5L * 1024 * 1024

        /** Mobile Chrome on Android. WeChat (mp.weixin.qq.com) returns a stub page to desktop or unknown agents. */
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private const val SNIFF_BYTES = 4_096

        private val META_CHARSET = Regex(
            """<meta\b[^>]*?charset\s*=\s*["']?\s*([A-Za-z0-9_:.\-]+)""",
            RegexOption.IGNORE_CASE,
        )

        fun isHtml(mime: String): Boolean = when (mime.lowercase(Locale.ROOT)) {
            "text/html", "application/xhtml+xml", "text/plain", "application/xml", "text/xml" -> true
            else -> false
        }

        private fun acceptLanguage(): String {
            val tag = Locale.getDefault().toLanguageTag()
            return if (tag.startsWith("en")) "$tag,en;q=0.9" else "$tag,en;q=0.8"
        }

        /** Decodes [bytes] following the HTML encoding sniffing order (simplified). */
        fun decode(bytes: ByteArray, headerCharset: String?): String {
            bom(bytes)?.let { (charset, skip) -> return String(bytes, skip, bytes.size - skip, charset) }
            val charset = charsetOf(headerCharset)
                ?: META_CHARSET.find(String(bytes, 0, minOf(bytes.size, SNIFF_BYTES), Charsets.ISO_8859_1))
                    ?.let { charsetOf(it.groupValues[1]) }
                    // A <meta> can't really declare UTF-16: the bytes up to it were ASCII.
                    ?.takeUnless { it.name().startsWith("UTF-16") }
                ?: Charsets.UTF_8
            return String(bytes, charset)
        }

        private fun bom(bytes: ByteArray): Pair<Charset, Int>? = when {
            bytes.startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
            bytes.startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
            bytes.startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
            else -> null
        }

        private fun ByteArray.startsWith(vararg prefix: Int): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }

        /** Resolves a label; GB2312/GBK pages often contain GB18030-only characters, so widen them. */
        private fun charsetOf(label: String?): Charset? {
            val name = label?.trim()?.trim('"', '\'')?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            val widened = when (name) {
                "gb2312", "gbk", "x-gbk", "gb_2312-80", "csgb2312" -> "GB18030"
                "iso-8859-1", "latin1", "us-ascii", "ascii" -> "windows-1252"
                else -> name
            }
            return try {
                Charset.forName(widened)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
