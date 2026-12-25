package com.yanchi.music.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WBI 签名的离线向量。
 *
 * 向量来自 2026-12-26 真实 `x/web-interface/nav` 回包（未登录，`code=-101` 但 `wbi_img` 照样在）：
 * img=7cd0849…077c + sub=4932caff…ac45 → mixin=ea1db124af3c7062474693fa704f4ff8。
 * 同一组参数在 Python 侧算出的 `w_rid` 是 4cff876b29a648d687419697c78e9f3e，这里对齐它。
 *
 * 为什么必须离线验：签名算错**不报错**，服务器只是回 0 条或风控页；而 B 站这台机器的出口
 * 2026-12-26 实测连非 wbi 的 `x/web-interface/view` 都是 412，联网跑单测只会得到假红。
 */
class WbiSignTest {

    private val mixin = "ea1db124af3c7062474693fa704f4ff8"

    @Test
    fun `换位表把 64 位原串压成 32 位 mixinKey`() {
        assertEquals(mixin, WbiSign.mixin(WbiSign.SELF_TEST_RAW))
        assertEquals(WbiSign.SELF_TEST_MIXIN, WbiSign.mixin(WbiSign.SELF_TEST_RAW))
    }

    @Test
    fun `原串不足 64 位直接空，不越界`() {
        assertEquals("", WbiSign.mixin("7cd084941338484aae1ad9425b84077c"))
    }

    @Test
    fun `从真实 nav 回包里挑 key，且不看 code`() {
        val nav = """
            {"code":-101,"message":"账号未登录","data":{"wbi_img":{
              "img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
              "sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}
        """.trimIndent()
        assertEquals(mixin, WbiSign.mixinFromNav(nav))
        assertNull(WbiSign.mixinFromNav("""{"code":-101,"data":{}}"""))
        assertNull(WbiSign.mixinFromNav("<html>412</html>"))
    }

    @Test
    fun `固定 wts 与 key 时 w_rid 可复现`() {
        val q = WbiSign.signQuery(
            mapOf("mid" to "546195", "ps" to "30", "pn" to "1"),
            mixin,
            wtsSec = 1798235068,
        )
        assertEquals(
            "mid=546195&pn=1&ps=30&wts=1798235068&w_rid=4cff876b29a648d687419697c78e9f3e",
            q,
        )
    }

    @Test
    fun `没有 key 就退裸 query，交给服务器回真错`() {
        val q = WbiSign.signQuery(mapOf("mid" to "1"), null, wtsSec = 100)
        assertEquals("mid=1&wts=100", q)
        assertTrue(!q.contains("w_rid"))
    }

    @Test
    fun `值里的五个特殊字符先删再编码`() {
        val q = WbiSign.signQuery(mapOf("kw" to "晴!天'()*"), null, wtsSec = 1)
        // 空格、中文都走 URLEncoder；被删掉的五个字符不该出现
        assertEquals("kw=%E6%99%B4%E5%A4%A9&wts=1", q)
    }
}
