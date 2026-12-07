package com.zenread.data.feeds.article

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Supplies the bytes of an article image for [ArticleEpub]. The caller decides
 * how to download and whether to scale or re-encode (docs/feeds.md §6.4: over
 * 1600 px becomes JPEG quality 85, GIF and SVG kept as is). Calls are blocking
 * and made one image at a time.
 *
 * The result must be JPEG, PNG, GIF, WebP or SVG (EPUB core media types; the
 * type is detected from the bytes). Anything else, a null result, an exception
 * or more than [ArticleEpub.MAX_IMAGE_BYTES] turns the image into a link to the
 * original.
 */
fun interface ImageSource {
    /**
     * @param url absolute image URL.
     * @param referer the article URL, for sites that check it (WeChat).
     * @return the image bytes, or null if it could not be fetched.
     */
    fun fetch(url: String, referer: String): ByteArray?
}

/**
 * Downloads images with OkHttp without scaling them. Sends a `Referer`
 * (`https://mp.weixin.qq.com/` for WeChat's image CDN, whose hotlink
 * protection rejects anything else, otherwise the article URL) and stops
 * reading after [maxBytes].
 */
class OkHttpImageSource(
    private val client: OkHttpClient,
    private val maxBytes: Long = ArticleEpub.MAX_IMAGE_BYTES,
) : ImageSource {
    override fun fetch(url: String, referer: String): ByteArray? {
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val request = Request.Builder()
            .url(httpUrl)
            .header("Referer", refererFor(httpUrl.host, referer))
            .header("Accept", ACCEPT)
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body
                val declared = body.contentLength()
                if (declared > maxBytes) return null
                val source = body.source()
                // request() returns false once the stream ends with fewer bytes buffered.
                if (source.request(maxBytes + 1)) return null
                source.buffer.readByteArray()
            }
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        /** Formats an EPUB can hold, so servers that negotiate do not answer with AVIF. */
        private const val ACCEPT = "image/webp,image/png,image/jpeg,image/gif,image/svg+xml;q=0.9,*/*;q=0.5"

        private val WECHAT_IMAGE_HOSTS = listOf("qpic.cn", "qlogo.cn", "weixin.qq.com")

        /** The `Referer` to send for an image on [imageHost] in an article at [articleUrl]. */
        fun refererFor(imageHost: String, articleUrl: String): String =
            if (WECHAT_IMAGE_HOSTS.any { imageHost == it || imageHost.endsWith(".$it") }) {
                "https://mp.weixin.qq.com/"
            } else {
                articleUrl
            }
    }
}
