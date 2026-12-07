package com.zenread.data.feeds.rsshub

import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.settings.FeedSettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * RSSHub routes (docs/feeds.md §4.2). RSSHub is only called over HTTP (AGPL-3.0, no code copied),
 * and no public instance is built in. Subscriptions store the full address; changing the instance
 * rewrites the prefix of every subscription that used the old one.
 */
object RssHub {
    /** Whether what the reader typed is a route such as `/bilibili/user/video/2267573`. */
    fun isRoute(input: String): Boolean {
        val text = input.trim()
        return text.startsWith("/") && !text.startsWith("//") && text.length > 1
    }

    /**
     * `https://host[:port][/path]` without a trailing slash, query or fragment; `https://` is added
     * when no scheme is given. Null for a blank or unusable address.
     */
    fun normalizeInstance(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        val withScheme = if (text.contains("://")) text else "https://$text"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        val base = url.newBuilder().query(null).fragment(null).build().toString()
        return base.trimEnd('/')
    }

    /** The full feed address for [route] on [instance]; null when no instance is set or [route] is not a route. */
    fun resolve(instance: String, route: String): String? {
        val base = normalizeInstance(instance) ?: return null
        if (!isRoute(route)) return null
        return base + route.trim()
    }

    /** [url] moved from instance [oldInstance] to [newInstance], or null when it is not on [oldInstance]. */
    fun replaceInstance(url: String, oldInstance: String, newInstance: String): String? {
        val old = normalizeInstance(oldInstance) ?: return null
        val new = normalizeInstance(newInstance) ?: return null
        if (url == old) return new
        val rest = url.removePrefix(old)
        if (rest == url || !(rest.startsWith("/") || rest.startsWith("?"))) return null
        return new + rest
    }
}

/** Changes the RSSHub instance setting and moves existing subscriptions with it. */
@Singleton
class RssHubInstanceChanger @Inject constructor(
    private val settings: FeedSettingsRepository,
    private val repository: FeedRepository,
) {
    /**
     * Saves [newInstance] (blank clears it). When an instance was set before and the new one is
     * valid, feeds on the old instance are rewritten to the new one; returns how many were.
     */
    suspend fun setInstance(newInstance: String): Int {
        val old = settings.current().rssHubInstance
        settings.setRssHubInstance(newInstance)
        val new = RssHub.normalizeInstance(newInstance) ?: return 0
        if (old.isEmpty() || old == new) return 0
        return repository.rewriteUrls { RssHub.replaceInstance(it, old, new) }
    }
}
