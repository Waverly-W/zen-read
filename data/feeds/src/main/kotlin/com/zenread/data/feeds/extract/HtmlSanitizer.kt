package com.zenread.data.feeds.extract

import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities

/**
 * Makes a downloaded page inert before it is loaded into the extraction WebView (docs/feeds.md §7):
 * the page's own code must never run there, only the injected Readability.js. Everything else in
 * the DOM is kept, because Readability scores the page by its structure.
 *
 * - removes `<script>`, `<iframe>`, `<frame>`, `<object>`, `<embed>`, `<applet>`, `<portal>` and
 *   `<meta http-equiv="refresh">`;
 * - removes every `on*` event attribute and `javascript:` / `vbscript:` / `data:text/html` URLs;
 * - replaces `<noscript>` with the images inside it (a lazy-loading placeholder `<img>` right
 *   before it is dropped, like Readability's own `_unwrapNoscriptImages`); other `<noscript>`
 *   content is dropped, as Readability would do anyway;
 * - copies lazy-loading `data-src`-style attributes into an empty or `data:` placeholder `src`
 *   (WeChat image URLs carry no file extension, so Readability's own fix-up misses them);
 * - re-declares the charset as UTF-8, since the WebView receives an already decoded string.
 *
 * [prepare] then gets the cleaned document, so further changes (ReadabilityPrep) share one parse.
 */
object HtmlSanitizer {

    private val REMOVED_ELEMENTS = listOf("script", "iframe", "frame", "frameset", "object", "embed", "applet", "portal")

    private val URL_ATTRIBUTES = setOf(
        "href", "src", "action", "formaction", "data", "poster", "background", "cite", "xlink:href",
        "srcset", "ping", "longdesc", "manifest", "codebase", "lowsrc", "dynsrc",
    )

    private val LAZY_SRC_ATTRIBUTES = listOf("data-src", "data-original", "data-actualsrc", "data-lazy-src", "data-url")

    fun sanitize(html: String, baseUrl: String, prepare: (Document) -> Unit = {}): String {
        val doc = Jsoup.parse(html, baseUrl)
        doc.select(REMOVED_ELEMENTS.joinToString(",")).remove()
        doc.select("meta[http-equiv]").filter { it.attr("http-equiv").equals("refresh", ignoreCase = true) }.forEach { it.remove() }
        unwrapNoscriptImages(doc)
        for (element in doc.getAllElements()) stripAttributes(element)
        fixLazyImages(doc)
        prepare(doc)
        declareUtf8(doc)
        doc.outputSettings()
            .prettyPrint(false)
            .charset(Charsets.UTF_8)
            .escapeMode(Entities.EscapeMode.base)
        return doc.outerHtml()
    }

    private fun stripAttributes(element: Element) {
        val doomed = element.attributes().asList().filter { attr ->
            val key = attr.key.lowercase(Locale.ROOT)
            key.startsWith("on") || (key in URL_ATTRIBUTES && isScriptUrl(attr.value)) ||
                // <svg><animate attributeName="href" to="javascript:…">
                (key in setOf("to", "from", "values") && isScriptUrl(attr.value))
        }
        doomed.forEach { element.removeAttr(it.key) }
    }

    /** Matches the URL schemes browsers execute, ignoring the whitespace and control chars they skip. */
    internal fun isScriptUrl(value: String): Boolean {
        val normalized = buildString {
            for (c in value) if (c > ' ' && c != '\u007F') append(c.lowercaseChar())
        }
        return normalized.startsWith("javascript:") || normalized.startsWith("vbscript:") ||
            normalized.startsWith("data:text/html")
    }

    private fun unwrapNoscriptImages(doc: Document) {
        for (noscript in doc.select("noscript")) {
            // jsoup parses <noscript> in <body> as markup but keeps it as raw text in <head>.
            val images = noscript.select("img").ifEmpty {
                Jsoup.parseBodyFragment(noscript.wholeText(), doc.location()).select("img")
            }.map { it.clone() }
            if (images.isEmpty()) {
                noscript.remove()
                continue
            }
            val previous = noscript.previousElementSibling()
            if (images.size == 1 && previous != null && previous.normalName() == "img" && isPlaceholder(previous)) {
                previous.remove()
            }
            images.forEach { noscript.before(it) }
            noscript.remove()
        }
    }

    private fun isPlaceholder(img: Element): Boolean {
        val src = img.attr("src").trim()
        return src.isEmpty() || src.startsWith("data:") || LAZY_SRC_ATTRIBUTES.any { img.hasAttr(it) }
    }

    private fun fixLazyImages(doc: Document) {
        for (img in doc.select("img")) {
            val src = img.attr("src").trim()
            if (src.isNotEmpty() && !src.startsWith("data:")) continue
            val lazy = LAZY_SRC_ATTRIBUTES.firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotEmpty() && !it.startsWith("data:") && !isScriptUrl(it) }
            } ?: continue
            img.attr("src", lazy)
        }
    }

    private fun declareUtf8(doc: Document) {
        doc.select("meta[charset]").remove()
        doc.select("meta[http-equiv]").filter { it.attr("http-equiv").equals("content-type", ignoreCase = true) }.forEach { it.remove() }
        doc.head().prependElement("meta").attr("charset", "utf-8")
    }
}
