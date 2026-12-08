package com.zenread.data.feeds.extract

import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * Reshapes a page that Readability.js (kept unmodified) misreads, before it runs
 * (docs/feeds.md §7, §16.2). Applied after [HtmlSanitizer] on the same document.
 *
 * - **Wrapper chains are collapsed.** Readability passes a paragraph's score to only a few
 *   ancestors, weaker at each level, and then joins the best block with its siblings. BBC
 *   News nests every few paragraphs four `<div>`s deep (`ComponentWrapper > Spacer > div >
 *   RichTextContainer > p`), so the blocks' common parent gets almost nothing and only one
 *   block of the article is kept. A `<div>` or `<section>` whose only content is another one
 *   that itself holds block elements takes over that one's children; classes and the id are
 *   merged, so Readability's class-name hints still apply. A wrapper around inline content
 *   only (an ad slot's "Advertisement" label) is left alone, as Readability treats those
 *   differently.
 * - **Screen-reader-only text is removed** (`visually-hidden`, `sr-only`, `screen-reader-text`).
 *   It is hidden by CSS that the extraction WebView never loads, so it would otherwise show up
 *   in the article: BBC's "Image caption, ", "Image source, " and the "By" glued to the
 *   author's name.
 */
internal object ReadabilityPrep {

    private val WRAPPERS = setOf("div", "section")

    private val BLOCKS = setOf(
        "div", "section", "article", "main", "header", "footer", "aside", "nav", "p", "ul", "ol", "dl",
        "h1", "h2", "h3", "h4", "h5", "h6", "figure", "blockquote", "pre", "table", "hr", "form",
        "address", "details",
    )

    /** One class name: `visually-hidden`, `sr-only`, BBC's `ssrcss-i2z2ig-VisuallyHidden` … */
    private val SCREEN_READER_ONLY = Regex(
        "(?:^|[-_])(?:visually-?hidden|sr-only|screen-?reader-(?:text|only))(?:$|[-_])",
        RegexOption.IGNORE_CASE,
    )

    fun prepare(doc: Document) {
        removeScreenReaderText(doc)
        collapseWrappers(doc.body())
    }

    internal fun removeScreenReaderText(doc: Document) {
        doc.body().select("[class]")
            .filter { element -> isScreenReaderOnly(element.classNames()) }
            .forEach(Element::remove)
    }

    // Tailwind's `md:not-sr-only` shows the element again on larger screens.
    private fun isScreenReaderOnly(classNames: Set<String>): Boolean =
        classNames.any(SCREEN_READER_ONLY::containsMatchIn) &&
            classNames.none { it.contains("not-sr-only", ignoreCase = true) }

    internal fun collapseWrappers(root: Element) {
        // A snapshot in document order: inner wrappers that get unwrapped are detached (no parent).
        for (outer in root.select("div, section")) {
            if (outer.parent() == null) continue
            while (true) {
                val inner = onlyWrappedChild(outer) ?: break
                mergeAttributes(outer, inner)
                inner.unwrap()
            }
        }
    }

    private fun onlyWrappedChild(outer: Element): Element? {
        if (outer.childrenSize() != 1) return null
        val inner = outer.child(0)
        if (inner.normalName() !in WRAPPERS) return null
        if (inner.children().none { it.normalName() in BLOCKS }) return null
        val othersEmpty = outer.childNodes().all { node ->
            node === inner || node is Comment || (node is TextNode && node.isBlank)
        }
        return inner.takeIf { othersEmpty }
    }

    private fun mergeAttributes(outer: Element, inner: Element) {
        val classes = (outer.classNames() + inner.classNames())
        if (classes.isNotEmpty()) outer.attr("class", classes.joinToString(" "))
        if (outer.id().isEmpty() && inner.id().isNotEmpty()) outer.id(inner.id())
    }
}
