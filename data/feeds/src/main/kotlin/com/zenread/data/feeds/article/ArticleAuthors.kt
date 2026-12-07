package com.zenread.data.feeds.article

/**
 * Bylines as pages print them ("作者：阮一峰", "文 / 张三", "By Jane Doe") reduced to the name, for
 * the article's byline and `dc:creator` (which the shelf shows as the author).
 */
object ArticleAuthors {
    private val PREFIX = Regex(
        """^(?:(?:作者|原作者|撰文|文字|文|记者|编辑|来源)\s*[:：/／|｜]\s*|(?:文|撰文)\s+|(?:by|written by|author)\s*[:：]?\s+)""",
        RegexOption.IGNORE_CASE,
    )

    /** The cleaned name, or null when nothing is left. */
    fun clean(author: String?): String? {
        var text = author?.trim()?.replace(Regex("""\s+"""), " ") ?: return null
        while (true) {
            val stripped = PREFIX.replaceFirst(text, "").trim()
            if (stripped == text) break
            text = stripped
        }
        return text.trim('·', '|', '｜', '-', ' ').takeIf { it.isNotEmpty() }
    }
}
