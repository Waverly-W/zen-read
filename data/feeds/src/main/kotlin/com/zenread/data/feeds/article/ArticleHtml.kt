// Lazy-image promotion follows Readability.js `_fixLazyImages`
// (https://github.com/mozilla/readability, Apache-2.0). The tracking-pixel
// check is adapted from Twine's ArticleHtmlParser.isTrackingOrTinyImage
// (https://github.com/msasikanth/twine, core/network/.../parser/common/ArticleHtmlParser.kt,
// Copyright 2026 Sasikanth Miriyampalli, GPL-3.0).
package com.zenread.data.feeds.article

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

/** Cleaned article body: XHTML-safe markup for inside `<body>`, plus its image URLs. */
data class CleanedHtml(
    /** Well-formed XHTML fragment (no `<html>` / `<body>` wrapper). */
    val html: String,
    /** Absolute `src` of every remaining `<img>`, in document order, without duplicates. */
    val images: List<String>,
)

/**
 * Cleans article HTML for an EPUB chapter (docs/feeds.md §6.4): only body
 * markup survives (jsoup [Safelist]), scripts, styles, classes and event
 * attributes are gone, relative links become absolute, lazy-loaded images get
 * a real `src` and 1×1 tracking pixels are dropped. The output uses jsoup's XML
 * syntax, so it can be placed in an XHTML document as is.
 */
object ArticleHtml {
    /** Attributes that hold the real image on lazy-loading sites; the first one present wins. */
    private val LAZY_SRC_ATTRIBUTES = listOf(
        "data-src", // WeChat, most lazy-load libraries
        "data-original", // jQuery lazyload
        "data-lazy-src", // WordPress plugins
        "data-original-src",
        "data-actualsrc", // Zhihu
        "data-url",
    )
    private val LAZY_SRCSET_ATTRIBUTES = listOf("data-srcset", "data-lazy-srcset", "srcset")

    /** Removed with their content before cleaning; the Safelist would otherwise keep their text. */
    private const val REMOVED = "script, style, noscript, template, iframe, frame, object, embed, svg, " +
        "math, canvas, form, button, input, select, textarea, audio, video, link, meta"

    private val SAFELIST: Safelist = Safelist()
        .addTags(
            "p", "br", "div", "section", "span", "h1", "h2", "h3", "h4", "h5", "h6",
            "ul", "ol", "li", "dl", "dt", "dd", "blockquote", "q", "cite", "pre", "code", "kbd", "samp",
            "var", "table", "caption", "colgroup", "col", "thead", "tbody", "tfoot", "tr", "th", "td",
            "img", "figure", "figcaption", "a", "em", "strong", "b", "i", "u", "s", "del", "ins",
            "sub", "sup", "small", "mark", "abbr", "hr", "ruby", "rt", "rp",
        )
        .addAttributes("a", "href", "title")
        .addAttributes("img", "src", "alt", "title")
        .addAttributes("ol", "start")
        .addAttributes("td", "colspan", "rowspan")
        .addAttributes("th", "colspan", "rowspan")
        .addAttributes("abbr", "title")
        .addProtocols("a", "href", "http", "https", "mailto")
        .addProtocols("img", "src", "http", "https")

    private val trackingFilename = Regex("(?:^|[._-])1x1(?:[._-]|$)", RegexOption.IGNORE_CASE)
    private val srcsetCandidate = Regex("""(\S+?)(?:\s+(\d+(?:\.\d+)?)([wx]))?\s*(?:,|$)""")

    fun clean(html: String, baseUrl: String): CleanedHtml {
        val dirty = Jsoup.parse(stripInvalidXmlChars(html), baseUrl)
        dirty.select(REMOVED).remove()
        dirty.select("picture").forEach(::unwrapPicture)
        dirty.select("img").forEach { img ->
            val src = imageSource(img)
            if (src == null || isTrackingPixel(img, src)) {
                img.remove()
            } else {
                img.attr("src", src)
            }
        }

        // With preserveRelativeLinks off (the default) the Cleaner resolves
        // href/src against the base URI and drops what it cannot resolve.
        val clean = Cleaner(SAFELIST).clean(dirty)
        clean.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)

        val images = LinkedHashSet<String>()
        clean.select("img").forEach { img ->
            val src = img.attr("src")
            if (src.isEmpty()) {
                img.remove()
            } else {
                images += src
                if (!img.hasAttr("alt")) img.attr("alt", "")
            }
        }
        return CleanedHtml(html = clean.body().html(), images = images.toList())
    }

    /** `<picture>`: keep only its `<img>`, borrowing a `<source>` srcset when the img has nothing. */
    private fun unwrapPicture(picture: Element) {
        val img = picture.selectFirst("img")
        if (img != null && img.attr("src").isBlank() && !img.hasAttr("srcset")) {
            picture.select("source").firstNotNullOfOrNull { it.attr("srcset").ifBlank { null } }
                ?.let { img.attr("srcset", it) }
        }
        picture.select("source").remove()
        picture.unwrap()
    }

    /** The URL that actually shows the image, resolved against the base, or null. */
    private fun imageSource(img: Element): String? {
        LAZY_SRC_ATTRIBUTES.firstOrNull { img.attr(it).isNotBlank() && !isDataUri(img.attr(it)) }
            ?.let { return img.absUrl(it).ifEmpty { null } }
        val src = img.attr("src").trim()
        if (src.isNotEmpty() && !isDataUri(src)) return img.absUrl("src").ifEmpty { null }
        for (name in LAZY_SRCSET_ATTRIBUTES) {
            val best = largestCandidate(img.attr(name)) ?: continue
            img.attr("zr-srcset", best)
            return img.absUrl("zr-srcset").ifEmpty { null }.also { img.removeAttr("zr-srcset") }
        }
        return null
    }

    /** The widest (or highest density) candidate of a `srcset`. */
    private fun largestCandidate(srcset: String): String? {
        if (srcset.isBlank()) return null
        var best: String? = null
        var bestScore = -1.0
        for (match in srcsetCandidate.findAll(srcset.trim())) {
            val url = match.groupValues[1].trimEnd(',')
            if (url.isEmpty() || isDataUri(url)) continue
            val score = match.groupValues[2].toDoubleOrNull()?.let { if (match.groupValues[3] == "w") it else it * 1000 } ?: 0.0
            if (score > bestScore) {
                best = url
                bestScore = score
            }
        }
        return best
    }

    private fun isTrackingPixel(img: Element, src: String): Boolean {
        if (dimension(img, "width") == 1 || dimension(img, "height") == 1) return true
        val path = src.substringBefore('?').substringBefore('#')
        val filename = path.substringAfterLast('/')
        return filename.equals("pixel.gif", ignoreCase = true) ||
            path.contains("/1x1/") ||
            trackingFilename.containsMatchIn(filename)
    }

    /** Width or height from the attribute or an inline style, in px; null when unknown. */
    private fun dimension(img: Element, name: String): Int? {
        img.attr(name).trim().removeSuffix("px").trim().toIntOrNull()?.let { return it }
        val style = img.attr("style")
        return Regex("""(?:^|;)\s*$name\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE).find(style)
            ?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun isDataUri(value: String) = value.trimStart().startsWith("data:", ignoreCase = true)

    /** Drops characters XML 1.0 forbids, which jsoup would otherwise copy into the output. */
    internal fun stripInvalidXmlChars(text: String): String {
        var i = 0
        val out = StringBuilder(text.length)
        while (i < text.length) {
            val c = text[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    out.append(c).append(text[i + 1])
                    i++
                }
                Character.isSurrogate(c) -> Unit
                c == '\t' || c == '\n' || c == '\r' -> out.append(c)
                c < ' ' || c == '￾' || c == '￿' -> Unit
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }
}
