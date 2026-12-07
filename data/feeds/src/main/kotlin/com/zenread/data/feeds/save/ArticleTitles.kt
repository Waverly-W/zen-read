package com.zenread.data.feeds.save

import java.util.Locale

/**
 * Removes the site name that pages append to their `<title>` ("标题 - 少数派", "Title | The Verge").
 * Readability.js already does this for Latin titles by counting words, which does not work for
 * Chinese, so it is done here for every title, but only when the suffix really is the site's
 * name (one of [stripSiteSuffix]'s `siteNames`, or the host's main label).
 */
internal object ArticleTitles {
    /** Longest first, so " - " wins over "-" at the same position. */
    private val SEPARATORS = listOf(
        " - ", " | ", " – ", " — ", " · ", " :: ", " _ ", " / ",
        "｜", "_", " -", "- ", "|", "–", "—",
    )

    fun stripSiteSuffix(title: String, siteNames: List<String?>, host: String? = null): String {
        val trimmed = title.trim()
        val names = buildSet {
            siteNames.forEach { name -> name?.let(::key)?.takeIf { it.isNotEmpty() }?.let(::add) }
            host?.let(::hostLabel)?.let(::add)
        }
        if (names.isEmpty()) return trimmed
        // Leftmost separator whose remainder is the site name, optionally followed by a slogan
        // after another separator ("标题 - 少数派 - 高效工作，品质生活").
        var index = 0
        while (index < trimmed.length) {
            val separator = SEPARATORS.firstOrNull { trimmed.startsWith(it, index) }
            if (separator != null) {
                val prefix = trimmed.substring(0, index).trim()
                val suffix = trimmed.substring(index + separator.length).trim()
                if (prefix.isNotEmpty() && isSiteSuffix(suffix, names)) return prefix
            }
            index++
        }
        return trimmed
    }

    private fun isSiteSuffix(suffix: String, names: Set<String>): Boolean {
        if (key(suffix) in names) return true
        for (separator in SEPARATORS) {
            val head = suffix.substringBefore(separator, missingDelimiterValue = "")
            if (head.isNotEmpty() && key(head) in names) return true
        }
        return false
    }

    /** Case- and space-insensitive comparison key. */
    private fun key(text: String): String =
        text.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

    /** `www.theverge.com` → `theverge`; `blog.example.co.uk` → `example`. */
    internal fun hostLabel(host: String): String? {
        val labels = host.lowercase(Locale.ROOT).trim('.').split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return labels.firstOrNull()
        val secondLevel = labels[labels.size - 2]
        // co.uk, com.cn, net.au …
        return if (secondLevel in SECOND_LEVEL_SUFFIXES && labels.size >= 3) labels[labels.size - 3] else secondLevel
    }

    private val SECOND_LEVEL_SUFFIXES = setOf("co", "com", "net", "org", "gov", "edu", "ac")
}
