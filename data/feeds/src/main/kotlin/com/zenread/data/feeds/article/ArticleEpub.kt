package com.zenread.data.feeds.article

import com.zenread.data.library.txt.EpubParts
import com.zenread.data.library.txt.EpubZipWriter
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode

/** An extracted article, the input of [ArticleEpub] (docs/feeds.md §6.4, §7). */
data class ArticleContent(
    /** The address the article was fetched from; written as `dc:source` and the "original" link. */
    val url: String,
    /** [UrlNormalizer.normalize] of [url]; the EPUB identifier is derived from it. */
    val normalizedUrl: String,
    val title: String,
    val author: String?,
    val siteName: String?,
    /** Publication time in epoch milliseconds. */
    val publishedAt: Long?,
    /** Article body HTML; cleaned again with [ArticleHtml.clean] before writing. */
    val html: String,
    /** `og:image` or similar; the first body image is used when this is null or fails. */
    val coverUrl: String?,
)

/** What [ArticleEpub.write] produced; mostly for logging and tests. */
data class ArticleEpubResult(
    val language: String,
    /** Images packed into `OEBPS/images/`, the cover included. */
    val packedImages: Int,
    /** Images replaced by a link to the original (failed, too large, unsupported, over the limit). */
    val linkedImages: Int,
    /** Images left as remote `<img>` (preview mode). */
    val remoteImages: Int,
    val hasCover: Boolean,
)

/**
 * Turns an article into a single-chapter EPUB 3 (with an NCX), the same layout
 * as the TXT import (ARCHITECTURE §20): `mimetype`, `META-INF/container.xml`,
 * `OEBPS/images/…`, `OEBPS/text/00001.xhtml`, `style.css`, `nav.xhtml`,
 * `toc.ncx`, `content.opf`.
 *
 * Output is reproducible: the same [ArticleContent], image bytes and [zone]
 * give the same bytes (fixed zip timestamps, `dcterms:modified` and an
 * identifier derived from the normalised URL).
 */
object ArticleEpub {
    /** Larger images are linked instead of packed. */
    const val MAX_IMAGE_BYTES: Long = 5L * 1024 * 1024

    /** Images after this many (cover included) are linked instead of packed. */
    const val MAX_IMAGES = 60

    private const val CHAPTER = "text/00001.xhtml"

    /**
     * @param images downloads images for packing; null keeps every image as a
     *   remote `<img>`, which is what the preview uses (docs/feeds.md §8). No
     *   cover is written in that case.
     * @param zone time zone for the publication date shown in the chapter and
     *   in `dc:date`.
     */
    fun write(
        article: ArticleContent,
        images: ImageSource?,
        out: OutputStream,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ArticleEpubResult {
        val cleaned = ArticleHtml.clean(article.html, article.url)
        val body = Jsoup.parseBodyFragment(cleaned.html, article.url)
        val title = article.title.trim().ifEmpty { article.siteName?.trim().orEmpty() }.ifEmpty { article.url }
        removeDuplicateTitle(body, title)
        val language = detectLanguage(title + " " + body.body().text())
        val identifier = "urn:uuid:" + EpubParts.uuidFrom(sha256(article.normalizedUrl))
        val date = article.publishedAt?.let {
            DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(it).atZone(zone))
        }

        val zip = EpubZipWriter(out)
        zip.writeMimetype()
        zip.entry("META-INF/container.xml", EpubParts.CONTAINER_XML)

        val packed = ArrayList<PackedImage>()
        var linked = 0
        var cover: PackedImage? = null
        if (images != null) {
            val byUrl = HashMap<String, PackedImage?>()
            fun pack(url: String): PackedImage? = byUrl.getOrPut(url) {
                if (packed.size >= MAX_IMAGES) return@getOrPut null
                val bytes = try {
                    images.fetch(url, article.url)
                } catch (e: Exception) {
                    if (e is InterruptedException) throw e
                    null
                }
                val type = bytes?.takeIf { it.isNotEmpty() && it.size <= MAX_IMAGE_BYTES }?.let(ImageType::sniff)
                    ?: return@getOrPut null
                val image = PackedImage("images/" + (packed.size + 1).toString().padStart(5, '0') + "." + type.extension, type)
                zip.binaryEntry("OEBPS/" + image.href, bytes, stored = type.stored)
                packed += image
                image
            }
            article.coverUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { cover = pack(absolute(article.url, it)) }
            for (img in body.select("img")) {
                val image = pack(img.attr("src"))
                if (image != null) {
                    img.attr("src", "../" + image.href)
                } else {
                    replaceWithLink(img, language)
                    linked++
                }
            }
            if (cover == null) cover = packed.firstOrNull()
        }
        val remote = if (images == null) body.select("img").size else 0

        zip.entry("OEBPS/$CHAPTER", chapter(article, title, date, language, body))
        zip.entry("OEBPS/style.css", STYLE)
        zip.entry("OEBPS/nav.xhtml", nav(title, language))
        zip.entry("OEBPS/toc.ncx", ncx(title, identifier, language))
        zip.entry("OEBPS/content.opf", opf(article, title, date, identifier, language, packed, cover, remote > 0))
        zip.finish()

        return ArticleEpubResult(
            language = language,
            packedImages = packed.size,
            linkedImages = linked,
            remoteImages = remote,
            hasCover = cover != null,
        )
    }

    private class PackedImage(val href: String, val type: ImageType)

    internal enum class ImageType(val mediaType: String, val extension: String, val stored: Boolean) {
        JPEG("image/jpeg", "jpg", true),
        PNG("image/png", "png", true),
        GIF("image/gif", "gif", true),
        WEBP("image/webp", "webp", true),
        SVG("image/svg+xml", "svg", false),
        ;

        companion object {
            fun sniff(b: ByteArray): ImageType? {
                fun at(i: Int, vararg v: Int) = b.size >= i + v.size && v.indices.all { (b[i + it].toInt() and 0xFF) == v[it] }
                return when {
                    at(0, 0xFF, 0xD8, 0xFF) -> JPEG
                    at(0, 0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
                    at(0, 'G'.code, 'I'.code, 'F'.code, '8'.code) -> GIF
                    at(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) && at(8, 'W'.code, 'E'.code, 'B'.code, 'P'.code) -> WEBP
                    isSvg(b) -> SVG
                    else -> null
                }
            }

            private fun isSvg(b: ByteArray): Boolean {
                val head = String(b, 0, minOf(b.size, 1024), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                return head.startsWith("<") && head.contains("<svg")
            }
        }
    }

    private fun absolute(base: String, url: String): String =
        base.toHttpUrlOrNull()?.resolve(url)?.toString() ?: url

    /**
     * Readability usually strips the title from the body, but not always: when the page's `<title>`
     * differs from its headline (BBC Sport), or the feed's title is used. The chapter header
     * already shows the title, so a heading that repeats it before any text is removed, however
     * deeply it is nested (Readability wraps the body in `<div>`s) and ignoring case, spacing and
     * punctuation (’ against ').
     */
    internal fun removeDuplicateTitle(body: Document, title: String) {
        val key = titleKey(title).ifEmpty { return }
        for (element in body.body().select("*")) {
            if (element.normalName() in setOf("h1", "h2", "h3")) {
                if (titleKey(element.text()) == key) element.remove()
                return
            }
            if (element.ownText().isNotBlank()) return
        }
    }

    private fun titleKey(text: String): String = text.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    /** An image that could not be packed becomes a link to the original (or plain text inside a link). */
    private fun replaceWithLink(img: Element, language: String) {
        val label = img.attr("alt").trim().ifEmpty { if (language == "zh") "[图片]" else "[Image]" }
        if (img.parents().any { it.tagName() == "a" }) {
            img.replaceWith(TextNode(label))
        } else {
            val link = Element("a").attr("href", img.attr("src"))
            link.appendText(label)
            img.replaceWith(link)
        }
    }

    private fun detectLanguage(text: String): String {
        var cjk = 0
        var other = 0
        for (c in text) {
            when {
                c in '㐀'..'鿿' || c in '豈'..'﫿' || c in '぀'..'ヿ' ||
                    c in '가'..'힯' -> cjk++
                c.isLetter() -> other++
            }
        }
        return if (cjk > other) "zh" else "en"
    }

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private fun esc(text: String) = EpubParts.escapeXml(text)

    /**
     * The page head the article reader styles like a newspaper (reader/engine `ArticleStyle`):
     * a kicker with the site, the headline, a byline (author and date) and the source link.
     * Older saved articles have a single byline paragraph "author · site · date"; the style
     * reads both.
     */
    private fun chapter(article: ArticleContent, title: String, date: String?, language: String, body: Document): String {
        body.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)
        val author = ArticleAuthors.clean(article.author)
        val site = article.siteName?.trim()?.takeIf { it.isNotEmpty() }
        val source = if (language == "zh") "原文链接" else "Original article"
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" ")
            append("xml:lang=\"$language\" lang=\"$language\">\n")
            append("<head>\n<title>").append(esc(title)).append("</title>\n")
            append("<link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/>\n</head>\n<body>\n")
            append("<header class=\"article-header\">\n")
            if (site != null) append("<p class=\"kicker\">").append(esc(site)).append("</p>\n")
            append("<h1>").append(esc(title)).append("</h1>\n")
            if (author != null || date != null) {
                append("<p class=\"byline\">")
                if (author != null) append("<span class=\"author\">").append(esc(author)).append("</span>")
                if (author != null && date != null) append("<span class=\"sep\"> · </span>")
                if (date != null) append("<span class=\"date\">").append(esc(date)).append("</span>")
                append("</p>\n")
            }
            append("<p class=\"source\"><a href=\"").append(esc(article.url)).append("\">").append(source).append("</a></p>\n")
            append("</header>\n")
            append(body.body().html()).append('\n')
            append("</body>\n</html>\n")
        }
    }

    private fun nav(title: String, language: String): String {
        val heading = if (language == "zh") "目录" else "Contents"
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" " +
            "xml:lang=\"$language\" lang=\"$language\">\n" +
            "<head>\n<title>${esc(title)}</title>\n</head>\n<body>\n" +
            "<nav epub:type=\"toc\" id=\"toc\">\n<h1>$heading</h1>\n<ol>\n" +
            "<li><a href=\"$CHAPTER\">${esc(title)}</a></li>\n" +
            "</ol>\n</nav>\n</body>\n</html>\n"
    }

    private fun ncx(title: String, identifier: String, language: String): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\" xml:lang=\"$language\">\n" +
            "<head>\n<meta name=\"dtb:uid\" content=\"$identifier\"/>\n" +
            "<meta name=\"dtb:depth\" content=\"1\"/>\n" +
            "<meta name=\"dtb:totalPageCount\" content=\"0\"/>\n" +
            "<meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n</head>\n" +
            "<docTitle><text>${esc(title)}</text></docTitle>\n<navMap>\n" +
            "<navPoint id=\"nav1\" playOrder=\"1\"><navLabel><text>${esc(title)}</text></navLabel>" +
            "<content src=\"$CHAPTER\"/></navPoint>\n" +
            "</navMap>\n</ncx>\n"

    private fun opf(
        article: ArticleContent,
        title: String,
        date: String?,
        identifier: String,
        language: String,
        images: List<PackedImage>,
        cover: PackedImage?,
        remoteImages: Boolean,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\" ")
        append("xml:lang=\"$language\">\n")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        append("<dc:identifier id=\"book-id\">$identifier</dc:identifier>\n")
        append("<dc:title>${esc(title)}</dc:title>\n")
        ArticleAuthors.clean(article.author)?.let { append("<dc:creator>${esc(it)}</dc:creator>\n") }
        article.siteName?.trim()?.takeIf { it.isNotEmpty() }?.let { append("<dc:publisher>${esc(it)}</dc:publisher>\n") }
        append("<dc:source>${esc(article.url)}</dc:source>\n")
        date?.let { append("<dc:date>$it</dc:date>\n") }
        append("<dc:language>$language</dc:language>\n")
        append("<meta property=\"dcterms:modified\">${EpubParts.MODIFIED}</meta>\n")
        // EPUB 2 readers find the cover through this; EPUB 3 uses properties="cover-image".
        cover?.let { append("<meta name=\"cover\" content=\"${imageId(images.indexOf(it))}\"/>\n") }
        append("</metadata>\n<manifest>\n")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
        append("<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
        append("<item id=\"d00001\" href=\"$CHAPTER\" media-type=\"application/xhtml+xml\"")
        // Preview: the chapter loads remote images.
        if (remoteImages) append(" properties=\"remote-resources\"")
        append("/>\n")
        images.forEachIndexed { i, image ->
            append("<item id=\"${imageId(i)}\" href=\"${image.href}\" media-type=\"${image.type.mediaType}\"")
            if (image === cover) append(" properties=\"cover-image\"")
            append("/>\n")
        }
        append("</manifest>\n<spine toc=\"ncx\">\n<itemref idref=\"d00001\"/>\n</spine>\n</package>\n")
    }

    private fun imageId(index: Int) = "img" + (index + 1).toString().padStart(5, '0')

    private const val STYLE = "img { max-width: 100%; height: auto; }\n" +
        ".article-header { margin-bottom: 2em; }\n" +
        ".article-header h1 { margin-bottom: 0.5em; }\n" +
        ".kicker, .byline, .source { margin: 0.25em 0; font-size: 0.85em; opacity: 0.7; text-indent: 0; }\n" +
        "pre { white-space: pre-wrap; }\n" +
        "table { border-collapse: collapse; }\n" +
        "th, td { border: 1px solid currentColor; padding: 0.25em 0.5em; }\n"
}
