package com.yanchi.music.data.source.decl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `via`（走 WebView 借页面身份）的配置口径。
 *
 * 只测解析，不测执行：执行那半段要真的 Android WebView，宿主机跑不起来，
 * 硬写只会变成假绿。执行侧靠 `tools/probe_via.py` 在宿主机真 Chrome 上先探一遍
 * （同一个页面、同一条 match，先确认真能截到请求，再去写配置）。
 */
class ViaConfigTest {

    private fun cfg(via: String) = """
        {
          "schema": 1,
          "id": "probexm",
          "search": {
            "url": "https://www.ximalaya.com/revision/search",
            "listPath": "data.track.docs",
            "fields": { "id": "id", "title": "title" },
            "via": $via
          }
        }
    """.trimIndent()

    @Test
    fun `正常写法：web 页面 + match + 默认值`() {
        val c = SourceConfigParser.parse(
            cfg(
                """{"web":"https://www.ximalaya.com/search/${'$'}{keyword:path}",
                    "match":"revision/search","cookieHost":"www.ximalaya.com"}""",
            ),
        )
        val v = c.search.via!!
        assertEquals("revision/search", v.match)
        assertEquals("www.ximalaya.com", v.cookieHost)
        assertEquals(20_000L, v.waitMs)
        assertTrue("默认走手机 UA", v.mobileUa)
        assertTrue(v.page.contains("\${keyword:path}"))
    }

    @Test
    fun `没有 via 就是普通 HTTP 源`() {
        // `"via": null` 在 JSON 里是合法写法，解析时应当当成「没有」
        assertNull(SourceConfigParser.parse(cfg("null")).search.via)
    }

    @Test
    fun `缺 web 或 page 时装载就报错`() {
        try {
            SourceConfigParser.parse(cfg("""{"match":"revision/search"}"""))
            fail("缺 web 不该装得上")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("via 缺 web"))
        }
    }

    @Test
    fun `缺 match 时装载就报错`() {
        try {
            SourceConfigParser.parse(cfg("""{"web":"https://www.ximalaya.com/search/晴天"}"""))
            fail("缺 match 不该装得上")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("via 缺 match"))
        }
    }

    @Test
    fun `wait 会被夹在 2 秒到 120 秒之间`() {
        val lo = SourceConfigParser.parse(
            cfg("""{"web":"https://a.com","match":"x","wait":"200"}"""),
        )
        assertEquals(2_000L, lo.search.via!!.waitMs)
        val hi = SourceConfigParser.parse(
            cfg("""{"web":"https://a.com","match":"x","wait":"999999"}"""),
        )
        assertEquals(120_000L, hi.search.via!!.waitMs)
    }

    @Test
    fun `native 默认开：配了 via 也先试原生直连`() {
        val v = SourceConfigParser.parse(
            cfg("""{"web":"https://a.com","match":"x"}"""),
        ).search.via!!
        assertTrue("默认先原生，页面只当兜底", v.native)
    }

    @Test
    fun `写着 native false 的站才无条件开页`() {
        val v = SourceConfigParser.parse(
            cfg("""{"web":"https://a.com","match":"x","native":"false"}"""),
        ).search.via!!
        assertEquals(false, v.native)
    }

    @Test
    fun `native 写垃圾值按默认 true 处理，不炸装载`() {
        val v = SourceConfigParser.parse(
            cfg("""{"web":"https://a.com","match":"x","native":"maybe"}"""),
        ).search.via!!
        assertTrue(v.native)
    }
}
