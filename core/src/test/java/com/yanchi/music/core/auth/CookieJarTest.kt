package com.yanchi.music.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 续期合并的纯逻辑单测。
 *
 * 断言用的都是站点真实下发的形状：抖音 `sid_guard` 是 `hash|到期秒|有效期`、
 * B站 `SESSDATA` 带 `Expires=…; HttpOnly`、退出登录是 `Max-Age=0`。
 */
class CookieJarTest {

    @Test
    fun `parse 保留顺序 同名后者覆盖`() {
        val jar = CookieJar.parse("a=1; b=2; a=3")
        assertEquals(listOf("a", "b"), jar.keys.toList())
        assertEquals("3", jar["a"])
        assertEquals("2", jar["b"])
    }

    @Test
    fun `Set-Cookie 新值覆盖同名并保留其余键`() {
        val old = "sessionid=old; ttwid=T1; uid_tt=U1"
        val merged = CookieJar.merge(
            old,
            listOf("sessionid=new; Path=/; Domain=.douyin.com; HttpOnly; Secure"),
        )
        assertEquals("sessionid=new; ttwid=T1; uid_tt=U1", merged)
    }

    @Test
    fun `只有属性没有值的不写进去`() {
        val merged = CookieJar.merge("a=1", listOf("b=; Path=/"))
        assertNull("空值不是一次有效写入，应判为无变化", merged)
    }

    @Test
    fun `Max-Age=0 是删除`() {
        val merged = CookieJar.merge("sessionid=x; ttwid=T", listOf("sessionid=; Max-Age=0; Path=/"))
        assertEquals("ttwid=T", merged)
    }

    @Test
    fun `Expires 早于现在 也是删除`() {
        val merged = CookieJar.merge(
            "a=1; b=2",
            listOf("a=; Expires=Wed, 30 Dec 2026 12:15:09 GMT; Path=/"),
            now = 1_800_000_000_000L, // 2027 年，已过
        )
        assertEquals("b=2", merged)
    }

    @Test
    fun `Expires 未到 按写入处理`() {
        val merged = CookieJar.merge(
            "SESSDATA=old",
            listOf("SESSDATA=new; Expires=Wed, 30 Dec 2026 20:15:09 GMT; Path=/; HttpOnly"),
            now = 1_790_000_000_000L, // 2026-09 左右，还没到
        )
        assertEquals("SESSDATA=new", merged)
    }

    @Test
    fun `一模一样就返回 null 不写盘`() {
        val merged = CookieJar.merge(
            "sid_guard=h%7C1798632909; ttwid=T",
            listOf("sid_guard=h%7C1798632909; Path=/"),
        )
        assertNull(merged)
    }

    @Test
    fun `同名两份会话拿到手时 只留最后一条`() {
        // 真实形状：退出只过期了 path=/ 那条，/passport 下面那条老 sessionid 还活着，
        // CookieManager.getCookie 会把两个 sessionid 一起吐出来。原样存、原样发，
        // 服务端按第一条取值 = 上一轮已过期的会话，接口回 20003。
        val raw = "sessionid=old; sid_guard=old%7C1798632909%7C21600; " +
            "sessionid=new; sid_guard=new%7C1798654254%7C21600; uid_tt=U"
        val jar = CookieJar.parse(raw)
        assertEquals("new", jar["sessionid"])
        assertEquals("new%7C1798654254%7C21600", jar["sid_guard"])
        assertEquals(3, jar.size)
    }

    @Test
    fun `抖音 sid_guard 续期换 hash 与到期秒`() {
        val old = "sessionid=abc; sid_guard=abc%7C1798632909%7C21600%7CWed%2C+30-Dec-2026+18%3A15%3A09+GMT; uid_tt=U"
        val fresh = "abc%7C1798654509%7C21600%7CWed%2C+30-Dec-2026+22%3A15%3A09+GMT"
        val merged = CookieJar.merge(old, listOf("sid_guard=$fresh; Path=/; Domain=.douyin.com"))
        assertEquals("sessionid=abc; sid_guard=$fresh; uid_tt=U", merged)
    }
}
