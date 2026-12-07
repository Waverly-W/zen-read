package com.zenread.data.feeds.save

import org.junit.Assert.assertEquals
import org.junit.Test

class ArticleTitlesTest {
    private fun strip(title: String, vararg names: String?, host: String? = null) =
        ArticleTitles.stripSiteSuffix(title, names.toList(), host)

    @Test
    fun stripsChineseSiteSuffixes() {
        assertEquals("如何高效阅读", strip("如何高效阅读 - 少数派", "少数派"))
        assertEquals("如何高效阅读", strip("如何高效阅读 | 少数派", "少数派"))
        assertEquals("如何高效阅读", strip("如何高效阅读_新浪网", "新浪网"))
        assertEquals("如何高效阅读", strip("如何高效阅读｜少数派", "少数派"))
    }

    @Test
    fun stripsSiteFollowedBySlogan() {
        assertEquals("如何高效阅读", strip("如何高效阅读 - 少数派 - 高效工作，品质生活", "少数派"))
    }

    @Test
    fun matchesHostLabelWhenNoSiteName() {
        assertEquals("Apple unveils a thing", strip("Apple unveils a thing | The Verge", null, host = "www.theverge.com"))
        assertEquals("A story", strip("A story - BBC", null, host = "www.bbc.co.uk"))
    }

    @Test
    fun keepsTitlesWhoseSuffixIsNotTheSite() {
        assertEquals("Kotlin - Kotlin 2.0 released", strip("Kotlin - Kotlin 2.0 released", "Kotlin"))
        assertEquals("左 - 右", strip("左 - 右", "少数派"))
        assertEquals("e-mail tips", strip("e-mail tips", "mail"))
        assertEquals("少数派", strip("少数派", "少数派"))
        assertEquals("Plain title", strip("  Plain title  "))
    }

    @Test
    fun keepsInnerSeparators() {
        assertEquals("A - B", strip("A - B - Example", "Example"))
    }
}
