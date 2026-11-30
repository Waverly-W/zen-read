package com.zenread.reader.comic

import java.io.Closeable
import java.io.File
import java.io.InputStream

/**
 * One page of a comic. [name] (the path inside the archive) is the page's identity;
 * [index] is only meaningful in the current page order (docs/comic-reader.md §4.1).
 */
data class ComicPage(val index: Int, val name: String, val size: Long)

/** Pixel size of a page as stored, before any scaling or cropping. */
data class PageSize(val width: Int, val height: Int) {
    val isWide: Boolean get() = width > height
}

/** The fields of ComicRack's ComicInfo.xml that Zen Read uses (§4.4). */
data class ComicInfo(
    val title: String? = null,
    val series: String? = null,
    val number: String? = null,
    val writers: List<String> = emptyList(),
    val pencillers: List<String> = emptyList(),
    val language: String? = null,
    val publisher: String? = null,
    val summary: String? = null,
    val genres: List<String> = emptyList(),
    /** `<Manga>YesAndRightToLeft</Manga>`. */
    val rightToLeft: Boolean = false,
    val pages: List<ComicInfoPage> = emptyList(),
)

/** `<Pages><Page Image="…" Type="…" DoublePage="…"/>`; [image] is the 0-based page index. */
data class ComicInfoPage(val image: Int, val type: String? = null, val doublePage: Boolean = false)

/** A comic's pages, already in page order. Not thread-confined; implementations limit their own concurrency. */
interface ComicSource : Closeable {
    val pages: List<ComicPage>
    val comicInfo: ComicInfo?

    /** A new stream of the page's bytes on every call; the caller closes it. */
    suspend fun open(page: ComicPage): InputStream

    /** The page extracted to a cache file, for region (tiled) decoding (§5.2). */
    suspend fun file(page: ComicPage): File
}

/**
 * A comic location (§9.1): `epubcfi(/6/{2(page+1)}[name]@0:offset)`.
 * [name] is null for locations written before 0.7 (old page order); [offset] is the
 * position inside a webtoon page, 0–100.
 */
data class ComicLocation(val page: Int, val name: String? = null, val offset: Float? = null)
