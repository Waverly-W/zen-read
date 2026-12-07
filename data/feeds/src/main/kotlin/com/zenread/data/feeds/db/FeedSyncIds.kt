package com.zenread.data.feeds.db

import com.zenread.data.feeds.article.UrlNormalizer
import java.security.MessageDigest

/** Sync ids and record kinds of `feeds.db` (docs/feeds.md §11). */
object FeedSyncIds {
    const val KIND_FEED = "feed"
    const val KIND_FOLDER = "feedfolder"

    /** A feed's id: SHA-256 (hex) of its normalized address. */
    fun feedId(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(UrlNormalizer.normalize(url).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
