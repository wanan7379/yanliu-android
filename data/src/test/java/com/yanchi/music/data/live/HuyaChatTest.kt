package com.yanchi.music.data.live

import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.source.huya.HuyaChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 虎牙发送：注入脚本的转义 + 控制台回话判读。
 *
 * 页面侧那条路是 2026-12-30 宿主实发验过的（真点 2610 B 帧、合成事件同样 2610 B），
 * 这里守的是「别把正文拼进 JS 拼出语法错」和「OK/FAIL 别认错」这两件事。
 */
class HuyaChatTest {

    @Test
    fun `正文里的引号与反斜杠按JSON字面量转义`() {
        val s = HuyaChat.script("""he said "hi" \ ok""")
        assertTrue(s.contains("""var m = "he said \"hi\" \\ ok";"""))
        // 不能出现未转义的裸引号把脚本撕开
        assertTrue(!s.contains("""var m = "he said "hi""""))
    }

    @Test
    fun `中文正文原样进脚本`() {
        val s = HuyaChat.script("今晚打的不错")
        assertTrue(s.contains("var m = \"今晚打的不错\";"))
    }

    @Test
    fun `脚本装了WS钩子并点了发送按钮`() {
        val s = HuyaChat.script("x")
        assertTrue(s.contains("window.WebSocket = H"))
        assertTrue(s.contains("#pub_msg_input"))
        assertTrue(s.contains("#msg_send_bt"))
        assertTrue(s.contains("window.__hySent"))
    }

    @Test
    fun `OK回话判成功`() {
        assertEquals(DanmakuSendResult.Ok, HuyaChat.verdict("OK"))
    }

    @Test
    fun `FAIL回话带原话`() {
        val r = HuyaChat.verdict("FAIL 输入框填上了但发送帧没出去")
        assertTrue(r is DanmakuSendResult.Failed && r.message.contains("发送帧没出去"))
    }

    @Test
    fun `中间态不当作结论`() {
        assertNull(HuyaChat.verdict("busy"))
        assertNull(HuyaChat.verdict("some page log"))
    }
}
