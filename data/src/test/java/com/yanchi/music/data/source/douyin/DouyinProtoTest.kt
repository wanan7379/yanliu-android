package com.yanchi.music.data.source.douyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * 弹幕帧解析：PushFrame → gzip → Response → WebcastChatMessage。
 *
 * 样本按 Webcast 公开 .proto 手工拼字节（不引 protobuf 库），只覆盖「解出来的字段对不对」
 * 和「坏了不许抛」两件事；真实帧要真机抓，解析逻辑本身不依赖网络。
 */
class DouyinProtoTest {

    /** 极简 protobuf 写：只够拼测试帧 */
    private fun tag(no: Int, wt: Int) = varint(((no shl 3) or wt).toLong())

    private fun varint(v: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var x = v
        while (true) {
            val c = (x and 0x7F).toInt()
            x = x ushr 7
            if (x == 0L) {
                out.write(c)
                return out.toByteArray()
            }
            out.write(c or 0x80)
        }
    }

    private fun lenField(no: Int, b: ByteArray): ByteArray =
        tag(no, 2) + varint(b.size.toLong()) + b

    private fun varintField(no: Int, v: Long): ByteArray = tag(no, 0) + varint(v)

    private fun str(no: Int, s: String) = lenField(no, s.toByteArray(Charsets.UTF_8))

    private fun gzip(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(b) }
        return out.toByteArray()
    }

    private fun cat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** 一条 ChatMessage：user{nickname:"阿猫"} + content:"你好" */
    private fun chatMessage(text: String, nick: String): ByteArray =
        cat(lenField(2, str(3, nick)), str(3, text))

    /** Response{messages:[{method, payload}], internalExt:"ext1", needAck:true, heartbeat:10000} */
    private fun response(chat: ByteArray): ByteArray = cat(
        lenField(1, cat(str(1, "WebcastChatMessage"), lenField(2, chat))),
        str(5, "ext1"),
        varintField(8, 10_000L),
        varintField(9, 1L),
    )

    private fun pushFrame(payload: ByteArray, gzipped: Boolean): ByteArray = cat(
        varintField(2, 7L),
        str(6, if (gzipped) "gzip" else ""),
        str(7, "msg"),
        lenField(8, if (gzipped) gzip(payload) else payload),
    )

    @Test
    fun `chat 只取正文和昵称`() {
        val c = DouyinProto.chat(chatMessage("你好", "阿猫"))
        assertEquals("你好", c?.text)
        assertEquals("阿猫", c?.user)
    }

    @Test
    fun `正文为空的消息被丢掉`() {
        assertNull(DouyinProto.chat(chatMessage("", "阿猫")))
    }

    @Test
    fun `gzip 帧能解出消息与 ack 信息`() {
        val frame = DouyinProto.frame(pushFrame(response(chatMessage("主播好", "路人甲")), gzipped = true))
        assertTrue("帧应该带 gzip 标记", frame?.encoding == "gzip")
        val resp = DouyinProto.response(frame!!)!!
        assertEquals(1, resp.messages.size)
        assertEquals("WebcastChatMessage", resp.messages[0].method)
        assertEquals("ext1", resp.internalExt)
        assertTrue(resp.needAck)
        assertEquals(10_000L, resp.heartbeatMs)
        assertEquals("主播好", DouyinProto.chat(resp.messages[0].payload)?.text)
    }

    @Test
    fun `ack 帧自带 internalExt`() {
        val f = DouyinProto.frame(DouyinProto.ack(3L, "ext-abc"))!!
        val resp = DouyinProto.response(f)!!
        assertEquals("ext-abc", resp.internalExt)
        assertTrue(resp.messages.isEmpty())
    }

    @Test
    fun `gzip 标记但内容不是 gzip 时回 null 不抛`() {
        val broken = cat(str(6, "gzip"), str(7, "msg"), lenField(8, byteArrayOf(1, 2, 3)))
        assertNull(DouyinProto.response(DouyinProto.frame(broken)!!))
    }

    @Test
    fun `截断的帧不会崩`() {
        val full = pushFrame(response(chatMessage("你好", "阿猫")), gzipped = false)
        val cut = full.copyOfRange(0, full.size / 2)
        DouyinProto.frame(cut)?.let { DouyinProto.response(it) }
    }
}
