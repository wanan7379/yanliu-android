package com.yanchi.music.data.source.decl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `sign.kind` 的白名单口径。
 *
 * 为什么单拎出来测：白名单算法**绕过**了「selfTest 必填」这条铁律（wbi 的 wts 是动态的，
 * 写死 expect 换秒就错），所以配置解析必须严格——写错名字要当场炸，不能静默变成「不签名」。
 * 静默不签名的症状是接口回 0 条，看起来跟「这个源挂了」一模一样。
 */
class SignKindTest {

    private fun cfg(sign: String) = """
        {
          "schema": 1,
          "id": "probe",
          "search": {
            "url": "https://example.com/s",
            "listPath": "data.list",
            "fields": { "id": "id", "title": "title" },
            "sign": $sign
          }
        }
    """.trimIndent()

    @Test
    fun `kind 为 wbi 时接受，且跳过 selfTest 强制`() {
        val c = SourceConfigParser.parse(cfg("""{"kind":"wbi"}"""))
        assertEquals("wbi", c.search.sign?.kind)
        // 种子形状：没有 selfTest 也不该报问题，因为 wts 动态、给不出离线期望值
        assertNull(Signs.problem(c.search.sign!!))
    }

    @Test
    fun `陌生 kind 直接报错，并点出合法值`() {
        try {
            SourceConfigParser.parse(cfg("""{"kind":"douyin"}"""))
            fail("应该报错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("wbi"))
        }
    }

    @Test
    fun `不写 kind 时仍然强制 selfTest，装载当场就拒`() {
        // 装载器（SourceConfigParser.parse 尾部）会把 Signs.problem 的结论当失败原因抛出，
        // 所以这个洞在装的时候就堵住了，不需要等到第一次请求。
        try {
            SourceConfigParser.parse(cfg("""{"param":"sign","algo":"md5"}"""))
            fail("缺 selfTest 的签名不该装得上")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("selfTest"))
        }
    }
}
