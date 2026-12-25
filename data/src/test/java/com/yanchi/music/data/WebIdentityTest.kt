package com.yanchi.music.data

import com.yanchi.music.core.bridge.WebIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 身份池的纯逻辑口径。
 *
 * 只测不用 Android 的那半段（合并、判定、存取）；`of()` 要读 `CookieManager`，宿主机跑不了，
 * 硬测只能写成假绿。那条路靠宿主机真 Chrome + 真登录态探针验（`tools/probe_auth.py`）。
 */
class WebIdentityTest {

    @After
    fun clean() = WebIdentity.invalidate()

    @Test
    fun `合并时同名字段以浏览器那份为准，自存的补缺`() {
        val web = "SESSDATA=wb; uid=100"
        val mine = "SESSDATA=old; token=abc"
        val m = WebIdentity.mergeCookies(web, mine)
        assertTrue(m.contains("SESSDATA=wb"))
        assertFalse("过期的那份不该盖住新的", m.contains("old"))
        assertTrue("只在自存里有的要补进来", m.contains("token=abc"))
        assertTrue(m.contains("uid=100"))
    }

    @Test
    fun `空值、没有等号的片段都丢掉`() {
        assertEquals("a=1; b=2", WebIdentity.mergeCookies(" a=1 ;; junk ; b=2 ; ", null))
        assertEquals("", WebIdentity.mergeCookies(null, ""))
    }

    @Test
    fun `会话判定只看通用名，不猜站点`() {
        assertTrue(WebIdentity.hasSession("SESSDATA=xx; bili_jct=yy"))
        assertTrue(WebIdentity.hasSession("MUSIC_U=abc"))
        assertFalse("只有设备指纹不算登录", WebIdentity.hasSession("buvid3=x; _ga=1"))
    }

    @Test
    fun `存取与作废`() {
        WebIdentity.put("a.com", "k=v", "UA")
        assertNotNull(WebIdentity.get("a.com"))
        assertEquals("UA", WebIdentity.get("a.com")!!.ua)
        assertNull("没存过的域就是没有，不许编", WebIdentity.get("b.com"))
        WebIdentity.invalidate("a.com")
        assertNull(WebIdentity.get("a.com"))
    }

    @Test
    fun `过 30 分钟就算陈旧`() {
        val old = WebIdentity.Identity("a.com", "k=v", "UA", System.currentTimeMillis() - WebIdentity.TTL_MS - 1)
        val fresh = WebIdentity.Identity("a.com", "k=v", "UA", System.currentTimeMillis())
        assertFalse(old.fresh())
        assertTrue(fresh.fresh())
    }
}
