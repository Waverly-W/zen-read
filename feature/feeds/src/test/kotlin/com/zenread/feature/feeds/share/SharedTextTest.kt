package com.zenread.feature.feeds.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedTextTest {
    @Test
    fun findsFirstUrl() {
        assertEquals("https://mp.weixin.qq.com/s/abc", SharedText.firstUrl("好文 https://mp.weixin.qq.com/s/abc 来自微信"))
        assertEquals("https://example.com/a?b=1", SharedText.firstUrl("看看这个：https://example.com/a?b=1。"))
        assertEquals("http://example.com/x", SharedText.firstUrl("\"http://example.com/x\", and https://other.com"))
        assertEquals("https://example.com/p", SharedText.firstUrl("(see https://example.com/p)."))
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", SharedText.firstUrl("https://en.wikipedia.org/wiki/Foo_(bar)"))
        assertEquals("HTTPS://Example.com", SharedText.firstUrl("HTTPS://Example.com"))
    }

    @Test
    fun noUrl() {
        assertNull(SharedText.firstUrl(null))
        assertNull(SharedText.firstUrl("  "))
        assertNull(SharedText.firstUrl("just text, ftp://example.com"))
        assertNull(SharedText.firstUrl("https://"))
    }
}
