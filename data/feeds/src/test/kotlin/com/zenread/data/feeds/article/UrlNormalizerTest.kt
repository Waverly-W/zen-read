package com.zenread.data.feeds.article

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlNormalizerTest {
    private fun n(url: String) = UrlNormalizer.normalize(url)

    @Test
    fun lowercasesSchemeAndHostButNotPath() {
        assertEquals("https://example.com/Some/Path", n("HTTPS://Example.COM/Some/Path"))
    }

    @Test
    fun dropsDefaultPortAndFragment() {
        assertEquals("https://example.com/a", n("https://example.com:443/a#section-2"))
        assertEquals("http://example.com/a", n("http://example.com:80/a#x"))
        assertEquals("http://example.com:8080/a", n("http://example.com:8080/a"))
    }

    @Test
    fun removesTrackingParameters() {
        assertEquals(
            "https://example.com/post",
            n("https://example.com/post?utm_source=rss&utm_medium=feed&UTM_Campaign=x&fbclid=abc&gclid=1"),
        )
        assertEquals("https://example.com/post?id=3", n("https://example.com/post?spm=a.b.c&id=3&from=timeline"))
        assertEquals(
            "https://www.bilibili.com/video/BV1xx",
            n("https://www.bilibili.com/video/BV1xx?spm_id_from=333.1007&vd_source=abc&share_source=copy"),
        )
        assertEquals("https://example.com/", n("https://example.com/?isappinstalled=0&scene=1&share_token=t"))
    }

    @Test
    fun sortsRemainingParametersAndKeepsTheirEncoding() {
        assertEquals("https://example.com/s?a=1&b=x%20y&c=%E4%B8%AD", n("https://example.com/s?c=%E4%B8%AD&b=x%20y&a=1"))
        // Repeated names keep their relative order.
        assertEquals("https://example.com/s?a=2&a=1&b", n("https://example.com/s?b&a=2&a=1"))
        assertEquals("https://example.com/s?q=a+b", n("https://example.com/s?q=a+b&utm_term=x"))
    }

    @Test
    fun sameArticleFromDifferentSharesNormalisesTheSame() {
        val a = n("https://Example.com/2026/12/post?utm_source=rss&id=7#comments")
        val b = n("https://example.com:443/2026/12/post?id=7&from=singlemessage")
        assertEquals(a, b)
    }

    @Test
    fun weChatKeepsOnlyArticleIdentity() {
        val shared = "https://mp.weixin.qq.com/s?__biz=MzA5MDI0NjY3Mg==&mid=2650001&idx=1&sn=abcdef" +
            "&chksm=8b1234&scene=21&from=singlemessage&isappinstalled=0&clicktime=1700000000&enterid=17#wechat_redirect"
        val expected = "https://mp.weixin.qq.com/s?__biz=MzA5MDI0NjY3Mg%3D%3D&idx=1&mid=2650001&sn=abcdef"
        assertEquals(expected, n(shared))
        // `=` in a value is escaped, so both spellings of __biz agree.
        assertEquals(expected, n("https://mp.weixin.qq.com/s?__biz=MzA5MDI0NjY3Mg%3D%3D&mid=2650001&idx=1&sn=abcdef"))
    }

    @Test
    fun weChatShortLinkDropsAllParameters() {
        assertEquals(
            "https://mp.weixin.qq.com/s/AbC-dEf_123",
            n("https://mp.weixin.qq.com/s/AbC-dEf_123?scene=1&from=groupmessage&poc_token=xyz"),
        )
    }

    @Test
    fun otherWeChatPagesUseTheGenericRules() {
        assertEquals(
            "https://mp.weixin.qq.com/mp/profile_ext?__biz=X&action=home",
            n("https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=X&scene=124"),
        )
    }

    @Test
    fun leavesNonHttpUrlsAlone() {
        assertEquals("mailto:a@b.c", n("  mailto:a@b.c "))
        assertEquals("not a url", n("not a url"))
    }

    @Test
    fun knowsTrackingNames() {
        assertEquals(true, UrlNormalizer.isTracking("utm_content"))
        assertEquals(true, UrlNormalizer.isTracking("MSCLKID"))
        assertEquals(false, UrlNormalizer.isTracking("id"))
        assertEquals(false, UrlNormalizer.isTracking("page"))
    }
}
