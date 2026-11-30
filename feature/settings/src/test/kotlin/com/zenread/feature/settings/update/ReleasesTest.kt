package com.zenread.feature.settings.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun comparesVersionsNumberByNumber() {
        assertTrue(Releases.isNewer("0.6.0", "0.5.0"))
        assertTrue(Releases.isNewer("0.10.0", "0.9.2"))
        assertTrue(Releases.isNewer("1.0", "0.99.99"))
        assertTrue(Releases.isNewer("0.5.1", "0.5"))
        assertFalse(Releases.isNewer("0.5.0", "0.5.0"))
        assertFalse(Releases.isNewer("0.5", "0.5.0"))
        assertFalse(Releases.isNewer("0.4.9", "0.5.0"))
    }

    @Test
    fun ignoresSuffixesAndPrefixes() {
        assertFalse(Releases.isNewer("v0.5.0", "0.5.0-debug"))
        assertTrue(Releases.isNewer("v0.6.0", "0.5.0+build.7"))
    }

    @Test
    fun neverOffersAnUnreadableVersion() {
        assertFalse(Releases.isNewer("nightly", "0.5.0"))
        assertFalse(Releases.isNewer("", "0.5.0"))
        // An unreadable installed version (a local build) takes any real release.
        assertTrue(Releases.isNewer("0.5.0", "dev"))
    }

    @Test
    fun parsesTheLatestReleaseAndPicksTheApk() {
        val body = """
            {
              "tag_name": "v0.6.0",
              "html_url": "https://github.com/Waverly-W/zen-read/releases/tag/v0.6.0",
              "draft": false,
              "body": "## 新增\r\n- **书内搜索**：可以搜索整本书。\r\n\r\n## 安装\r\n下载 `zen-read-0.6.0.apk`",
              "assets": [
                {"name": "notes.txt", "browser_download_url": "https://example.invalid/notes.txt", "size": 10},
                {"name": "zen-read-0.6.0.apk", "browser_download_url": "https://github.com/Waverly-W/zen-read/releases/download/v0.6.0/zen-read-0.6.0.apk", "size": 17145000}
              ]
            }
        """.trimIndent()
        val release = Releases.parse(json, body)
        assertEquals("0.6.0", release.version)
        assertEquals(
            "https://github.com/Waverly-W/zen-read/releases/download/v0.6.0/zen-read-0.6.0.apk",
            release.downloadUrl,
        )
        assertEquals(17145000L, release.size)
        assertEquals("新增\n• 书内搜索：可以搜索整本书。", release.notes)
    }

    @Test
    fun fallsBackToTheReleasePageWithoutAnApk() {
        val body = """{"tag_name": "0.6.0", "html_url": "https://github.com/x/y/releases/tag/0.6.0", "body": null}"""
        val release = Releases.parse(json, body)
        assertEquals("https://github.com/x/y/releases/tag/0.6.0", release.downloadUrl)
        assertEquals(0L, release.size)
        assertEquals("", release.notes)
    }

    @Test
    fun plainNotesKeepNestedListsAndDropBlankRuns() {
        val notes = Releases.plainNotes("## 说明\n\n\n\n- 一\n  - 二\n* 三\n### Install\nchecksum")
        assertEquals("说明\n\n• 一\n  • 二\n• 三", notes)
    }
}
