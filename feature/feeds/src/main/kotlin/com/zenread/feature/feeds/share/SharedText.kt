package com.zenread.feature.feeds.share

/** Finds the web address in shared text such as "标题 https://mp.weixin.qq.com/s/abc 来自微信". */
internal object SharedText {
    // Stops at whitespace, quotes, angle brackets and full-width punctuation that apps put around links.
    private val URL = Regex("""https?://[^\s<>"'`，。、；：！？（）【】《》「」『』“”‘’…]+""", RegexOption.IGNORE_CASE)
    private const val TRAILING = ".,;:!?)]}'\"*_~"

    fun firstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL.find(text) ?: return null
        var url = match.value
        while (url.isNotEmpty() && url.last() in TRAILING) {
            // Keep a closing parenthesis that belongs to the URL (Wikipedia links).
            if (url.last() == ')' && url.count { it == '(' } >= url.count { it == ')' }) break
            url = url.dropLast(1)
        }
        val schemeEnd = url.indexOf("://") + 3
        return url.takeIf { it.length > schemeEnd }
    }
}
