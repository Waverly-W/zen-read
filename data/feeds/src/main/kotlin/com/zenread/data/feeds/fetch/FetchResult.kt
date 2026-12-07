package com.zenread.data.feeds.fetch

import java.nio.charset.Charset

/** Validators for a conditional GET (docs/feeds.md §5.3), stored per feed. */
data class ConditionalGet(val etag: String? = null, val lastModified: String? = null) {
    companion object {
        val NONE = ConditionalGet()
    }
}

sealed interface FetchResult {
    /** HTTP 304: the stored copy is current. Validators the server repeated or changed, else the ones sent. */
    data class NotModified(val conditionalGet: ConditionalGet) : FetchResult

    class Fetched(
        val bytes: ByteArray,
        /** Charset from Content-Type, if the server gave one; the parser falls back to the XML declaration. */
        val charset: Charset?,
        val contentType: String?,
        /** The URL after redirects. */
        val finalUrl: String,
        val conditionalGet: ConditionalGet,
        val headers: Map<String, List<String>>,
    ) : FetchResult {
        val etag: String? get() = conditionalGet.etag
        val lastModified: String? get() = conditionalGet.lastModified
    }

    data class Failed(
        val reason: Reason,
        /** HTTP status for [Reason.HTTP]. */
        val httpCode: Int? = null,
        /** For 429 / 503: how long to leave the host alone, from `Retry-After`; null when absent. */
        val retryAfterMillis: Long? = null,
        val message: String? = null,
    ) : FetchResult {
        val isRateLimited: Boolean get() = httpCode == 429 || httpCode == 503
    }

    enum class Reason {
        /** Not an http(s) URL. */
        INVALID_URL,
        /** DNS, connect, TLS, timeout, reset… */
        NETWORK,
        /** A non-2xx, non-304 response. */
        HTTP,
        /** The body is an image, PDF, archive or audio file. */
        NOT_A_FEED,
        TOO_LARGE,
    }
}
