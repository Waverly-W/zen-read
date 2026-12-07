package com.zenread.data.feeds.article

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleAuthorsTest {
    @Test
    fun `labels before the name are dropped`() {
        assertEquals("阮一峰", ArticleAuthors.clean("作者： 阮一峰"))
        assertEquals("阮一峰", ArticleAuthors.clean("作者:阮一峰"))
        assertEquals("张三", ArticleAuthors.clean("文 / 张三"))
        assertEquals("张三", ArticleAuthors.clean("文／张三"))
        assertEquals("Jane Doe", ArticleAuthors.clean("By Jane Doe"))
        assertEquals("Jane Doe", ArticleAuthors.clean("  by   Jane  Doe "))
        assertEquals("Jane Doe", ArticleAuthors.clean("Author: Jane Doe"))
    }

    @Test
    fun `names that only look like labels stay`() {
        assertEquals("阮一峰", ArticleAuthors.clean("阮一峰"))
        assertEquals("Byron Katie", ArticleAuthors.clean("Byron Katie"))
        assertEquals("文涛", ArticleAuthors.clean("文涛"))
    }

    @Test
    fun `empty input gives null`() {
        assertNull(ArticleAuthors.clean(null))
        assertNull(ArticleAuthors.clean("  "))
        assertNull(ArticleAuthors.clean("作者："))
    }
}
