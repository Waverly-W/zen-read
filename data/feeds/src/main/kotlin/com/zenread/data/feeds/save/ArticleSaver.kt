package com.zenread.data.feeds.save

import android.content.Context
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.ArticleDao
import com.zenread.core.database.ArticleEntity
import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.article.ArticleContent
import com.zenread.data.feeds.article.ArticleEpub
import com.zenread.data.feeds.article.ImageSource
import com.zenread.data.feeds.article.UrlNormalizer
import com.zenread.data.feeds.extract.ArticleExtractionException
import com.zenread.data.feeds.extract.ArticleExtractor
import com.zenread.data.feeds.extract.ArticleFetchException
import com.zenread.data.feeds.extract.ArticleFetcher
import com.zenread.data.library.BookImporter
import com.zenread.data.library.ImportOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Downloads and extracts a page. Throws like [ArticleFetcher.fetch] and [ArticleExtractor.extract]. */
internal fun interface PageLoader {
    suspend fun load(url: String): LoadedPage
}

/** Adds an EPUB file to the library ([BookImporter.importFile]). */
internal fun interface EpubImporter {
    suspend fun import(file: File, displayName: String): ImportOutcome
}

/**
 * Saves web articles to the shelf as single-chapter EPUBs (docs/feeds.md §6) and builds the
 * previews the reader opens before an article is saved (§8).
 *
 * Saving: normalize the URL → if an article with it is already saved, return that book →
 * otherwise fetch and extract the page, keeping the feed's own HTML when it is clearly longer
 * ([promote] instead reuses its preview's content, so CFIs carry over) → write the EPUB
 * with images → import it → record it in `articles`. Saves of the same URL run one after the
 * other, so a second one finds the first one's book.
 */
@Singleton
class ArticleSaver internal constructor(
    cacheDir: File,
    private val pages: PageLoader,
    private val importer: EpubImporter,
    private val articles: ArticleDao,
    private val images: ImageSource,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        fetcher: ArticleFetcher,
        extractor: ArticleExtractor,
        bookImporter: BookImporter,
        articles: ArticleDao,
        images: ResizingImageSource,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        cacheDir = context.cacheDir,
        pages = PageLoader { url ->
            val page = fetcher.fetch(url)
            val meta = withContext(Dispatchers.Default) { PageMeta.parse(page.html, page.url) }
            LoadedPage(page.url, extractor.extract(page.url, page.html), meta)
        },
        importer = EpubImporter(bookImporter::importFile),
        articles = articles,
        images = images,
        io = io,
    )

    private val feedsDir = File(cacheDir, "feeds")
    private val workDir = File(feedsDir, "tmp")
    internal val previews = ArticlePreviewCache(feedsDir)

    private val urlLocks = KeyedMutex()

    /** Guards "is this URL saved yet → import → insert the row" across different requested URLs. */
    private val storeLock = Mutex()

    /**
     * Saves the article at [url]. [fallback] is the feed's content for it, if it came from a
     * subscription; it is used when extraction fails or yields clearly less text.
     *
     * A preview of the same URL is not reused here, unlike [promote]: it may have been built from
     * the feed's summary alone, and nothing has been read or marked in it that would need its CFIs.
     * It is only the last resort when the page cannot be fetched and there is no [fallback].
     */
    suspend fun save(url: String, fallback: FallbackContent? = null): SaveResult {
        val normalized = httpNormalized(url) ?: return SaveResult.Failed(SaveFailure.INVALID_URL)
        return urlLocks.withLock(normalized) {
            articles.findByUrl(normalized)?.let { return@withLock SaveResult.Saved(it.bookId, alreadyExisted = true) }
            when (val result = fetchContent(url, fallback)) {
                is ContentResult.Loaded -> store(result.content, fallback?.feedUrl)
                is ContentResult.Failed -> {
                    val cached = previews.get(normalized) ?: return@withLock result.failure
                    store(cached.content, fallback?.feedUrl ?: cached.feedUrl)
                }
            }
        }
    }

    /** Saves a previewed article from the content its preview was built from (docs/feeds.md §8). */
    suspend fun promote(preview: ArticlePreview): SaveResult = urlLocks.withLock(preview.url) {
        articles.findByUrl(preview.url)?.let { return@withLock SaveResult.Saved(it.bookId, alreadyExisted = true) }
        val cached = previews.get(preview.url)
        if (cached != null) {
            store(cached.content, cached.feedUrl)
        } else {
            // The cache was cleared: fetch again. The text may differ, so positions may shift.
            when (val result = fetchContent(preview.url, null)) {
                is ContentResult.Failed -> result.failure
                is ContentResult.Loaded -> store(result.content, null)
            }
        }
    }

    /**
     * Fetches and extracts [url] without saving it. With [fallback], the longer of the extracted
     * text and the feed's HTML is used, and the feed's HTML is also used when fetching fails.
     */
    suspend fun fetchContent(url: String, fallback: FallbackContent? = null): ContentResult {
        if (httpNormalized(url) == null) return ContentResult.Failed(SaveResult.Failed(SaveFailure.INVALID_URL))
        var failure: SaveResult.Failed? = null
        val page = try {
            pages.load(url.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = classify(e)
            null
        }
        val content = withContext(Dispatchers.Default) { ArticleAssembler.assemble(url, page, fallback) }
            ?: return ContentResult.Failed(failure ?: SaveResult.Failed(SaveFailure.NO_ARTICLE))
        return ContentResult.Loaded(content)
    }

    /**
     * Writes a preview EPUB (images stay remote) to `cacheDir/feeds/<hash>.epub` and remembers
     * [content], so [promote] saves exactly this text.
     */
    suspend fun buildPreview(
        content: ArticleContent,
        feedUrl: String? = null,
        feedItemId: Long? = null,
    ): ArticlePreview = withContext(io) {
        previews.put(PreviewEntry(content, feedUrl))
        val target = previews.epubFile(content.normalizedUrl)
        val tmp = File(feedsDir, target.name + ".tmp")
        try {
            tmp.outputStream().buffered().use { ArticleEpub.write(content, images = null, out = it) }
            if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
        } finally {
            tmp.delete()
        }
        previews.prune()
        ArticlePreview(url = content.normalizedUrl, filePath = target.absolutePath, title = content.title, feedItemId = feedItemId)
    }

    /** [buildPreview] from the feed's own content, without touching the network. */
    suspend fun buildPreview(url: String, content: FallbackContent, feedItemId: Long? = null): ArticlePreview =
        buildPreview(ArticleAssembler.fromFallback(url, content), content.feedUrl, feedItemId)

    private suspend fun store(content: ArticleContent, feedUrl: String?): SaveResult {
        // A redirect may have led to an address that is already saved.
        articles.findByUrl(content.normalizedUrl)?.let { return SaveResult.Saved(it.bookId, alreadyExisted = true) }
        val epub = try {
            withContext(io) {
                workDir.mkdirs()
                File.createTempFile("article", ".epub", workDir).also { file ->
                    try {
                        file.outputStream().buffered().use { ArticleEpub.write(content, images, it) }
                    } catch (e: Throwable) {
                        file.delete()
                        throw e
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SaveResult.Failed(SaveFailure.IMPORT_FAILED, e.message ?: e.javaClass.simpleName)
        }
        try {
            return storeLock.withLock {
                articles.findByUrl(content.normalizedUrl)?.let { return@withLock SaveResult.Saved(it.bookId, alreadyExisted = true) }
                val (bookId, existed) = when (val outcome = importer.import(epub, fileName(content.title))) {
                    is ImportOutcome.Imported -> outcome.bookId to false
                    is ImportOutcome.Duplicate -> (outcome.bookId ?: return@withLock SaveResult.Failed(SaveFailure.IMPORT_FAILED, "duplicate")) to true
                    is ImportOutcome.Failed -> return@withLock SaveResult.Failed(SaveFailure.IMPORT_FAILED, outcome.reason)
                    is ImportOutcome.Unsupported -> return@withLock SaveResult.Failed(SaveFailure.IMPORT_FAILED, "unsupported")
                }
                val now = clock()
                val previous = articles.get(bookId)
                articles.upsert(
                    ArticleEntity(
                        bookId = bookId,
                        url = content.normalizedUrl,
                        siteName = content.siteName?.trim()?.takeIf { it.isNotEmpty() }
                            ?: content.url.toHttpUrlOrNull()?.host.orEmpty(),
                        feedUrl = feedUrl ?: previous?.feedUrl,
                        publishedAt = content.publishedAt,
                        savedAt = previous?.savedAt ?: now,
                        updatedAt = now,
                    ),
                )
                SaveResult.Saved(bookId, alreadyExisted = existed)
            }
        } finally {
            withContext(io + kotlinx.coroutines.NonCancellable) { epub.delete() }
        }
    }

    internal companion object {
        /** Normalized form of an http(s) [url], or null for anything else. */
        fun httpNormalized(url: String): String? {
            val parsed = url.trim().toHttpUrlOrNull() ?: return null
            return UrlNormalizer.normalize(parsed.toString())
        }

        fun fileName(title: String): String {
            val safe = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(80)
            return (safe.ifEmpty { "article" }) + ".epub"
        }

        fun classify(e: Exception): SaveResult.Failed = when (e) {
            is ArticleFetchException -> when {
                e.code == null -> SaveResult.Failed(SaveFailure.NETWORK, e.message)
                e.code !in 200..299 -> SaveResult.Failed(SaveFailure.HTTP_ERROR, e.message, e.code)
                else -> SaveResult.Failed(SaveFailure.UNSUPPORTED_PAGE, e.message)
            }
            is ArticleExtractionException -> SaveResult.Failed(SaveFailure.EXTRACTION_FAILED, e.message)
            is IllegalArgumentException -> SaveResult.Failed(SaveFailure.INVALID_URL, e.message)
            is IOException -> SaveResult.Failed(SaveFailure.NETWORK, e.message)
            else -> SaveResult.Failed(SaveFailure.EXTRACTION_FAILED, e.message ?: e.javaClass.simpleName)
        }
    }
}

/** One [Mutex] per key, dropped when nobody holds or waits for it. */
internal class KeyedMutex {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = HashMap<String, Entry>()

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(key, ::Entry).also { it.users++ } }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(key)
            }
        }
    }
}
