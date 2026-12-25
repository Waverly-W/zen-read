// Conditional GET adapted from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/{DefaultFetcher,BufferedSourceExt}.kt
// (the binary-signature check there is itself ported from NetNewsWire, MIT, as noted below).
// Changes: returns a FetchResult instead of throwing; reads Retry-After on 429/503; keeps the
// sent validators when a 304 omits them; caps the body size; never uses OkHttp's HTTP cache.
package com.zenread.data.feeds.fetch

import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex

/**
 * Downloads feeds (and, for discovery, web pages). Only conditional requests decide freshness:
 * the client's HTTP cache is removed because feeds that send month-long `Cache-Control` would
 * otherwise never be re-requested (docs/feeds.md §5.3).
 */
class FeedFetcher internal constructor(
    client: OkHttpClient,
    private val maxBytes: Long,
    private val clock: () -> Long,
) {
    @Inject
    constructor(client: OkHttpClient) : this(client, DEFAULT_MAX_BYTES, System::currentTimeMillis)

    private val client: OkHttpClient = client.newBuilder().cache(null).build()

    /** Runs on the IO dispatcher: the call itself is asynchronous, but reading the body blocks. */
    suspend fun fetch(url: String, conditionalGet: ConditionalGet = ConditionalGet.NONE): FetchResult = withContext(Dispatchers.IO) {
        val httpUrl = url.trim().toHttpUrlOrNull()
            ?: return@withContext FetchResult.Failed(FetchResult.Reason.INVALID_URL, message = "Not an http(s) URL")
        val request = Request.Builder()
            .url(httpUrl)
            .header("Accept", ACCEPT)
            .apply {
                conditionalGet.etag?.takeIf { it.isNotBlank() }?.let { header("If-None-Match", it) }
                conditionalGet.lastModified?.takeIf { it.isNotBlank() }?.let { header("If-Modified-Since", it) }
            }
            .build()
        val response = try {
            client.newCall(request).awaitResponse()
        } catch (e: IOException) {
            return@withContext FetchResult.Failed(FetchResult.Reason.NETWORK, message = e.javaClass.simpleName)
        }
        response.use { read(it, conditionalGet) }
    }

    private fun read(response: Response, sent: ConditionalGet): FetchResult {
        val received = ConditionalGet(
            etag = response.header("ETag"),
            lastModified = response.header("Last-Modified"),
        )
        if (response.code == 304) {
            return FetchResult.NotModified(
                ConditionalGet(etag = received.etag ?: sent.etag, lastModified = received.lastModified ?: sent.lastModified),
            )
        }
        if (!response.isSuccessful) {
            val retryAfter = if (response.code == 429 || response.code == 503) {
                parseRetryAfter(response.header("Retry-After"), clock())
            } else {
                null
            }
            return FetchResult.Failed(
                FetchResult.Reason.HTTP,
                httpCode = response.code,
                retryAfterMillis = retryAfter,
                message = response.message.ifBlank { null },
            )
        }
        val body = response.body
        val declared = body.contentLength()
        if (declared > maxBytes) return FetchResult.Failed(FetchResult.Reason.TOO_LARGE)
        val source = body.source()
        val bytes = try {
            if (source.isDefinitelyNotFeed()) return FetchResult.Failed(FetchResult.Reason.NOT_A_FEED)
            if (source.request(maxBytes + 1)) return FetchResult.Failed(FetchResult.Reason.TOO_LARGE)
            source.buffer.readByteArray()
        } catch (e: IOException) {
            return FetchResult.Failed(FetchResult.Reason.NETWORK, message = e.javaClass.simpleName)
        }
        val contentType = response.header("Content-Type")
        return FetchResult.Fetched(
            bytes = bytes,
            charset = contentType?.toMediaTypeOrNull()?.charset(),
            contentType = contentType,
            finalUrl = response.request.url.toString(),
            conditionalGet = received,
            headers = response.headers.toMultimap(),
        )
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 10L * 1024 * 1024

        private const val ACCEPT = "application/rss+xml, application/atom+xml, application/feed+json, " +
            "application/xml;q=0.9, text/xml;q=0.9, text/html;q=0.8, */*;q=0.5"
    }
}

/**
 * `Retry-After` as a delay in millis: delta-seconds or an HTTP-date. Null when absent or
 * unparseable; never negative.
 */
internal fun parseRetryAfter(value: String?, nowMillis: Long): Long? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    text.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
    return try {
        val at = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        (at - nowMillis).coerceAtLeast(0)
    } catch (_: Exception) {
        null
    }
}

/** Executes the call without blocking a thread; cancelling the coroutine cancels the call. */
internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _, value, _ -> value.close() }
            }
        },
    )
}

private val NOT_FEED_SIGNATURES = listOf(
    "89504e47".decodeHex(), // PNG
    "ffd8ff".decodeHex(), // JPEG
    "474946383761".decodeHex(), // GIF87a
    "474946383961".decodeHex(), // GIF89a
    "25504446".decodeHex(), // PDF
    "504b0304".decodeHex(), // ZIP
    "1f8b08".decodeHex(), // GZIP (a body OkHttp did not transparently decode)
    "49443303".decodeHex(), // MP3 (ID3v2.3)
)

/**
 * From Capy's BufferedSourceExt.kt, there ported from NetNewsWire (MIT):
 * https://github.com/Ranchero-Software/NetNewsWire/blob/d7c20f5fab7f44e5fd4ab5021df1687ecc31c4b2/Modules/Account/Sources/Account/LocalAccount/LocalAccountRefresher.swift#L291-L294
 */
internal fun BufferedSource.isDefinitelyNotFeed(): Boolean {
    val peek = peek()
    val available = if (peek.request(8)) 8L else peek.buffer.size
    if (available <= 0) return false
    val prefix = peek.readByteString(available)
    return NOT_FEED_SIGNATURES.any { prefix.startsWith(it) }
}
