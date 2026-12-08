package com.zenread.feature.settings.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A published version of the app: what the update dialog shows and where its APK is. */
data class AppRelease(
    val version: String,
    val notes: String,
    /** The APK's direct download link, or the release page when the release has no APK. */
    val downloadUrl: String,
    val pageUrl: String,
    /** APK size in bytes, or 0 when unknown. */
    val size: Long,
)

/**
 * Parses the CDN's latest.json and GitHub's "latest release" response, and compares versions.
 * Pure, for unit tests.
 */
internal object Releases {
    /** `latest/latest.json` on the download CDN, written by .github/scripts/publish-oss.sh. */
    @Serializable
    private data class CdnLatest(
        val version: String,
        /** The versioned APK on the CDN. */
        val url: String,
        /** The GitHub release page. */
        val releaseNotes: String,
        val size: Long = 0,
        /** The release body (Markdown); missing in files written before 0.15.6. */
        val notes: String? = null,
    )

    @Serializable
    private data class GitHubRelease(
        @SerialName("tag_name") val tagName: String,
        @SerialName("html_url") val htmlUrl: String,
        val body: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        @SerialName("browser_download_url") val url: String,
        val size: Long = 0,
    )

    fun parseCdn(json: Json, body: String): AppRelease {
        val latest = json.decodeFromString<CdnLatest>(body)
        require(latest.url.startsWith("https://")) { "Not an https download link" }
        return AppRelease(
            version = latest.version.removePrefix("v").removePrefix("V"),
            notes = plainNotes(latest.notes.orEmpty()),
            downloadUrl = latest.url,
            pageUrl = latest.releaseNotes,
            size = latest.size,
        )
    }

    fun parse(json: Json, body: String): AppRelease {
        val release = json.decodeFromString<GitHubRelease>(body)
        val apk = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
        return AppRelease(
            version = release.tagName.removePrefix("v").removePrefix("V"),
            notes = plainNotes(release.body.orEmpty()),
            downloadUrl = apk?.url ?: release.htmlUrl,
            pageUrl = release.htmlUrl,
            size = apk?.size ?: 0,
        )
    }

    /**
     * True when [latest] is a higher version than [current]. Versions are compared number by
     * number (`0.10.0` > `0.9.2`); anything after a `-` or `+` (`0.5.0-debug`) is ignored.
     */
    fun isNewer(latest: String, current: String): Boolean {
        val a = numbers(latest) ?: return false
        val b = numbers(current) ?: return true
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun numbers(version: String): List<Int>? = version.trim()
        .removePrefix("v")
        .substringBefore('-')
        .substringBefore('+')
        .split('.')
        .map { it.toIntOrNull() ?: return null }
        .takeIf { it.isNotEmpty() }

    /**
     * Release notes are Markdown; the dialog shows them as plain text. Drops heading marks,
     * emphasis and code ticks, turns list markers into bullets and stops before the
     * install/checksum section, which is for people downloading by hand.
     */
    fun plainNotes(markdown: String): String = markdown
        .replace("\r\n", "\n")
        .lineSequence()
        .takeWhile { !it.trim().matches(INSTALL_HEADING) }
        .map { line ->
            line.replace(HEADING, "")
                .replace(LIST_ITEM) { "${it.groupValues[1]}• " }
                .replace("**", "")
                .replace("`", "")
                .trimEnd()
        }
        .joinToString("\n")
        .replace(BLANK_RUNS, "\n\n")
        .trim()

    private val HEADING = Regex("""^\s{0,3}#{1,6}\s+""")
    private val LIST_ITEM = Regex("""^(\s*)[-*+]\s+""")
    private val BLANK_RUNS = Regex("""\n{3,}""")
    private val INSTALL_HEADING = Regex("""#{1,6}\s*(安装|Install(ation)?)\s*""", RegexOption.IGNORE_CASE)
}
