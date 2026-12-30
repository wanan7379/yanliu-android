package com.yanchi.music.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录态压缩 / 还原的单测。
 *
 * 断言用的都是真会遇到的形状：抖音那份 16670 字符的 Cookie、导出的多源 JSON。
 * 关键一条是「放不下剪贴板就压一层，粘回来能原样还原」——这条断了，
 * 用户点「复制全部登录态」要么闪退、要么贴回来的东西导不进去。
 */
class AuthPackerTest {

    @Test
    fun `压一层再还原 内容一字不差`() {
        val raw = buildString {
            append("{\"cookies\":{")
            repeat(200) { append("\"host$it.com\":\"sessionid=abc$it; ttwid=T$it\",") }
            append("\"www.douyin.com\":\"sessionid=fcfef4; sid_guard=9358|1798654254|21600\"")
            append("}}")
        }
        val packed = AuthPacker.pack(raw)
        assertTrue(AuthPacker.isPacked(packed))
        assertEquals(raw, AuthPacker.unpack(packed))
        // 结构重复的 JSON 压得动，不然这条路没意义
        assertTrue("压缩后应明显变小：${packed.length} vs ${raw.length}", packed.length < raw.length / 2)
    }

    @Test
    fun `中文与换行也能还原`() {
        val raw = "砚流登录态\n第二个源：空山心雨\n\t结尾"
        assertEquals(raw, AuthPacker.unpack(AuthPacker.pack(raw)))
    }

    @Test
    fun `放得下就原样给 不动内容`() {
        val raw = "a=1; b=2"
        assertEquals(raw, AuthPacker.forClipboard(raw))
        assertFalse(AuthPacker.isPacked(AuthPacker.forClipboard(raw)))
    }

    @Test
    fun `放不下自动压一层 且压完能还原`() {
        val raw = "k=v; ".repeat(AuthPacker.CLIP_LIMIT / 2)
        val clip = AuthPacker.forClipboard(raw)
        assertTrue(AuthPacker.isPacked(clip))
        assertEquals(raw, AuthPacker.unpack(clip))
    }

    @Test
    fun `压不动的乱码串 压完仍超限 交给导出文件那一档`() {
        // 真实的 2.6 MB 登录态里大半是 base64 票据（x_tt_token / bd_ticket_guard_pubKey），
        // gzip 基本压不动——这一档必须能被识别出来，不能声称「已复制」然后崩
        val rnd = java.util.Random(42)
        val bytes = ByteArray(300_000).also { rnd.nextBytes(it) }
        val raw = java.util.Base64.getEncoder().encodeToString(bytes)
        val clip = AuthPacker.forClipboard(raw)
        assertTrue("乱码串压完仍应超限：${clip.length}", clip.length > AuthPacker.CLIP_LIMIT)
        assertEquals(raw, AuthPacker.unpack(clip))
    }

    @Test
    fun `垃圾串还原不出东西 不瞎猜`() {
        assertNull(AuthPacker.unpack("YZ1:这不是base64"))
        assertNull(AuthPacker.unpack("YZ1:"))
        assertNull(AuthPacker.unpack("sessionid=abc"))
    }

    @Test
    fun `普通 Cookie 原文不会被当成压缩串`() {
        assertFalse(AuthPacker.isPacked("sessionid=abc; sid_guard=1|2|3"))
    }
}
