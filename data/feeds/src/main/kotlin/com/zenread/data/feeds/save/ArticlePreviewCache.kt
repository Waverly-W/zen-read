package com.zenread.data.feeds.save

import com.zenread.data.feeds.article.ArticleContent
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A previewed article: the exact content its preview EPUB was built from. */
internal data class PreviewEntry(
    val content: ArticleContent,
    val feedUrl: String? = null,
)

/**
 * Remembers the [ArticleContent] of recent previews (docs/feeds.md §8), so that saving a preview
 * rebuilds the EPUB from the same text instead of fetching the page again: the chapter is then
 * identical apart from its images and the reader's CFIs stay valid.
 *
 * Files live in [dir] (`cacheDir/feeds/`): `<key>.epub` (the preview) and `<key>.json` (the
 * content), where the key is a hash of the normalized URL. The last few entries are also kept
 * in memory. Only the newest [maxEntries] pairs are kept on disk; the system may clear the cache
 * directory at any time, in which case saving falls back to fetching the page again.
 */
internal class ArticlePreviewCache(private val dir: File, private val maxEntries: Int = 40) {
    private val memory = object : LinkedHashMap<String, PreviewEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreviewEntry>?) = size > MEMORY_ENTRIES
    }

    fun epubFile(normalizedUrl: String): File = File(dir, key(normalizedUrl) + ".epub")

    private fun jsonFile(normalizedUrl: String): File = File(dir, key(normalizedUrl) + ".json")

    fun put(entry: PreviewEntry) {
        val url = entry.content.normalizedUrl
        synchronized(memory) { memory[url] = entry }
        dir.mkdirs()
        val target = jsonFile(url)
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(encode(entry).toString())
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun get(normalizedUrl: String): PreviewEntry? {
        synchronized(memory) { memory[normalizedUrl] }?.let { return it }
        val file = jsonFile(normalizedUrl)
        if (!file.isFile) return null
        val entry = runCatching { decode(JSON.parseToJsonElement(file.readText()).jsonObject) }.getOrNull()
            ?.takeIf { it.content.normalizedUrl == normalizedUrl }
            ?: return null
        synchronized(memory) { memory[normalizedUrl] = entry }
        return entry
    }

    fun remove(normalizedUrl: String) {
        synchronized(memory) { memory.remove(normalizedUrl) }
        jsonFile(normalizedUrl).delete()
        epubFile(normalizedUrl).delete()
    }

    /** Deletes all but the newest [maxEntries] previews (by modification time). */
    fun prune() {
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".json") || f.name.endsWith(".epub")) } ?: return
        val groups = files.groupBy { it.name.substringBeforeLast('.') }
        if (groups.size <= maxEntries) return
        groups.entries
            .sortedByDescending { (_, group) -> group.maxOf { it.lastModified() } }
            .drop(maxEntries)
            .forEach { (_, group) -> group.forEach(File::delete) }
        synchronized(memory) {
            memory.keys.retainAll { jsonFile(it).isFile }
        }
    }

    companion object {
        private const val MEMORY_ENTRIES = 8
        private val JSON = Json { ignoreUnknownKeys = true }

        fun key(normalizedUrl: String): String =
            MessageDigest.getInstance("SHA-256").digest(normalizedUrl.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.take(32)

        fun encode(entry: PreviewEntry): JsonObject = buildJsonObject {
            val c = entry.content
            put("url", c.url)
            put("normalizedUrl", c.normalizedUrl)
            put("title", c.title)
            c.author?.let { put("author", it) }
            c.siteName?.let { put("siteName", it) }
            c.publishedAt?.let { put("publishedAt", it) }
            put("html", c.html)
            c.coverUrl?.let { put("coverUrl", it) }
            entry.feedUrl?.let { put("feedUrl", it) }
        }

        fun decode(json: JsonObject): PreviewEntry? {
            fun string(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val content = ArticleContent(
                url = string("url") ?: return null,
                normalizedUrl = string("normalizedUrl") ?: return null,
                title = string("title") ?: return null,
                author = string("author"),
                siteName = string("siteName"),
                publishedAt = (json["publishedAt"] as? JsonPrimitive)?.longOrNull,
                html = string("html") ?: return null,
                coverUrl = string("coverUrl"),
            )
            return PreviewEntry(content, string("feedUrl"))
        }
    }
}
