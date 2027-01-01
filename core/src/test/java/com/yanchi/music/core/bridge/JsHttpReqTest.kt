package com.yanchi.music.core.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脚本原生 HTTP 出口的**入参校验**（`JsHttpReq`）。
 *
 * 这条出口是给外置脚本用的，所以「只放行 http(s)」「头名不许带 CRLF」这两条
 * 不是什么洁癖，是脚本不该有的能力边界。发请求那半边要 WebView，只能在真机上验。
 */
class JsHttpReqTest {

    @Test
    fun 默认是GET且带兜底超时() {
        val r = JsHttpReq.of("https://m.douyu.com/api/cate/list", null)
        assertEquals("GET", r.method)
        assertEquals(0, r.headers.size)
        assertEquals("", r.body)
        assertEquals(JsHttpReq.DEFAULT_TIMEOUT, r.timeoutMs)
        assertTrue("GET 不该被当成 POST", !r.isPost)
    }

    @Test
    fun POST带表单体与自定义头() {
        val r = JsHttpReq.of(
            "https://www.douyu.com/wgapi/livenc/liveweb/follow/add",
            """{"method":"post","headers":{"Referer":"https://www.douyu.com/","X-A":"1"},"body":"rid=1&ctn=2"}""",
        )
        assertEquals("POST", r.method)
        assertTrue(r.isPost)
        assertEquals("rid=1&ctn=2", r.body)
        assertEquals("https://www.douyu.com/", r.headers["Referer"])
        assertEquals("1", r.headers["X-A"])
    }

    @Test
    fun 超时被夹到合法区间() {
        assertEquals(1_000L, JsHttpReq.of("https://a.com/x", """{"timeoutMs":10}""").timeoutMs)
        assertEquals(
            JsHttpReq.MAX_TIMEOUT,
            JsHttpReq.of("https://a.com/x", """{"timeoutMs":999999999}""").timeoutMs,
        )
    }

    @Test
    fun 非法头与空值头被丢掉() {
        val r = JsHttpReq.of(
            "https://a.com/x",
            """{"headers":{"Bad:Name":"1","Bad\rName":"2","Empty":"","Good":"ok"}}""",
        )
        assertEquals(1, r.headers.size)
        assertEquals("ok", r.headers["Good"])
    }

    @Test
    fun 只放行http与https() {
        for (bad in listOf("file:///etc/passwd", "javascript:alert(1)", "ftp://a.com/x", "data:text/plain,1")) {
            val ok = runCatching { JsHttpReq.of(bad, null) }.isFailure
            assertTrue("应当拒绝 $bad", ok)
        }
        assertEquals("http://a.com/x", JsHttpReq.of("http://a.com/x", null).url)
    }
}
