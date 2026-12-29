package com.yanchi.music.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页兜底 Cookie 域传递（L12）。样本取自斗鱼真实的两条登录态形态：
 * 登录发生在 `passport.douyu.com`，直播间页在 `www.douyu.com`。
 */
class WebCookieBridgeTest {

    @Test
    fun baseDomain_twoLabel() {
        assertEquals("douyu.com", WebCookieBridge.baseDomain("www.douyu.com"))
        assertEquals("douyu.com", WebCookieBridge.baseDomain("passport.douyu.com"))
        assertEquals("douyu.com", WebCookieBridge.baseDomain("DOUYU.COM"))
        assertEquals("localhost", WebCookieBridge.baseDomain("localhost"))
        assertEquals("127.0.0.1", WebCookieBridge.baseDomain("127.0.0.1"))
    }

    @Test
    fun baseDomain_twoLevelSuffixNotCut() {
        // 只切两段会得到 com.cn —— 那是「后缀」不是域，必须切三段
        assertEquals("douyu.com.cn", WebCookieBridge.baseDomain("www.douyu.com.cn"))
        assertEquals("bilibili.co.uk", WebCookieBridge.baseDomain("live.bilibili.co.uk"))
    }

    @Test
    fun sameSite_keepsHostFirstThenSiblings() {
        val entries = mapOf(
            "passport.douyu.com" to "dy_auth=AAA; dy_auth2=BBB",
            "www.douyu.com" to "dy_uid=42",
            "www.bilibili.com" to "SESSDATA=x",
        )
        val out = WebCookieBridge.sameSite(entries, "www.douyu.com")
        assertEquals(listOf("www.douyu.com", "passport.douyu.com"), out.map { it.first })
    }

    @Test
    fun plan_subdomainCookieGetsDomainAttribute() {
        val entries = mapOf("passport.douyu.com" to "dy_auth=AAA")
        val out = WebCookieBridge.plan(entries, "https://www.douyu.com/9999")
        assertEquals(1, out.size)
        assertEquals("https://douyu.com/", out[0].url)
        assertEquals("dy_auth=AAA; Domain=.douyu.com", out[0].cookie)
    }

    @Test
    fun plan_sameHostCookieNoDomainAttribute() {
        val entries = mapOf("www.douyu.com" to "dy_uid=42; dy_sig=Z")
        val out = WebCookieBridge.plan(entries, "https://www.douyu.com/9999")
        // host-only Cookie 不加 Domain：某些站方校验 host-only，加了反而丢
        assertEquals(listOf("dy_uid=42", "dy_sig=Z"), out.map { it.cookie })
        assertEquals(listOf("https://www.douyu.com/", "https://www.douyu.com/"), out.map { it.url })
    }

    @Test
    fun plan_sameNameDifferentHostTwoEntries() {
        val entries = mapOf(
            "www.douyu.com" to "dy_uid=42",
            "passport.douyu.com" to "dy_uid=99",
        )
        val out = WebCookieBridge.plan(entries, "https://www.douyu.com/1")
        // 精确 host 先入、同站子域后入；两者落在不同 url 上，所以是两条
        assertEquals(2, out.size)
        assertEquals("https://www.douyu.com/", out[0].url)
        assertEquals("https://douyu.com/", out[1].url)
    }

    @Test
    fun plan_skipsAttributesAndBlankValues() {
        val entries = mapOf("www.douyu.com" to "a=1; Path=/; Domain=.douyu.com; b=2; ; =x")
        val out = WebCookieBridge.plan(entries, "https://www.douyu.com/")
        assertEquals(listOf("a=1", "b=2"), out.map { it.cookie })
    }

    @Test
    fun plan_emptyWhenNoLoginState() {
        assertTrue(WebCookieBridge.plan(emptyMap(), "https://www.douyu.com/1").isEmpty())
    }

    @Test
    fun plan_otherSiteNotLeaked() {
        val entries = mapOf("www.bilibili.com" to "SESSDATA=secret")
        assertTrue(WebCookieBridge.plan(entries, "https://www.douyu.com/1").isEmpty())
    }
}
