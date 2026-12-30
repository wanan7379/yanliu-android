package com.yanchi.music.data.live

import com.yanchi.music.data.source.douyu.DouyuDanmaku
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 斗鱼弹幕 STT 协议编解码。
 *
 * 样本取自 2026-12-30 真连 `wss://danmuproxy.douyu.com:8506/` 收到的原始包
 * （房间 7719479，主播【电一】这游戏到底谁在赢啊）。
 */
class DouyuDanmakuTest {

    /** 真实 chatmsg 原样保留（含 `/` 分隔与 `@=` 赋值） */
    private val realChat =
        "type@=chatmsg/rid@=7719479/ct@=1/uid@=358881352/nn@=狠是强大22266/" +
            "txt@=打野控龙 还是厉害/cid@=fde5eb66fa0d4736cc5a790e00000000/" +
            "ic@=avatar_v3@S202102@S0a73e993255846b6b7db6cafe5a652b6/level@=9/sahf@=0/" +
            "cst@=1798583236473/bnn@=/bl@=0/b"

    @Test
    fun `pack 的长度字段是正文长加八`() {
        val text = "type@=mrkl/"
        val bytes = DouyuDanmaku.pack(text)
        // 正文 = text + \0
        assertEquals(text.toByteArray(Charsets.UTF_8).size + 1 + 12, bytes.size)
        val len = (bytes[0].toInt() and 0xff) or
            ((bytes[1].toInt() and 0xff) shl 8) or
            ((bytes[2].toInt() and 0xff) shl 16) or
            ((bytes[3].toInt() and 0xff) shl 24)
        assertEquals(text.toByteArray(Charsets.UTF_8).size + 1 + 8, len)
        // 第三头是小端 689（客户端上行）
        assertEquals(689, (bytes[8].toInt() and 0xff) or ((bytes[9].toInt() and 0xff) shl 8))
    }

    @Test
    fun `pack 的正文能原样 parse 回来`() {
        val text = "type@=loginreq/roomid@=2561707/"
        assertEquals(listOf(text), DouyuDanmaku.parse(DouyuDanmaku.pack(text)))
    }

    @Test
    fun `一个帧里塞两条消息都要解出来`() {
        val a = DouyuDanmaku.pack("type@=mrkl/")
        val b = DouyuDanmaku.pack("type@=loginreq/roomid@=1/")
        assertEquals(2, DouyuDanmaku.parse(a + b).size)
    }

    @Test
    fun `半截帧不能当成有效消息`() {
        val full = DouyuDanmaku.pack("type@=chatmsg/txt@=你好/")
        // 砍掉一半：长度字段说还有更多，这里必须直接停，不能切出乱码
        assertTrue(DouyuDanmaku.parse(full.copyOf(full.size / 2)).isEmpty())
    }

    @Test
    fun `真实 chatmsg 的字段`() {
        assertEquals("chatmsg", DouyuDanmaku.field(realChat, "type"))
        assertEquals("7719479", DouyuDanmaku.field(realChat, "rid"))
        assertEquals("狠是强大22266", DouyuDanmaku.field(realChat, "nn"))
        assertEquals("358881352", DouyuDanmaku.field(realChat, "uid"))
        assertEquals("1798583236473", DouyuDanmaku.field(realChat, "cst"))
        assertEquals("9", DouyuDanmaku.field(realChat, "level"))
        // 头像字段里带 `@S`（转义过的 `/`），原样取出即可 —— 这里不负责还原，交给 unescape
        assertTrue(DouyuDanmaku.field(realChat, "ic").startsWith("avatar_v3@S202102"))
    }

    @Test
    fun `字段里的转义要还原成斜杠和艾特`() {
        assertEquals("打野/还是厉害", DouyuDanmaku.unescape("打野@S还是厉害"))
        assertEquals("我是@某人", DouyuDanmaku.unescape("我是@A某人"))
        // 先 @A 再 @S，顺序错了会把 @A 变成 @ 之后又被当成分隔符
        assertEquals("a@b/c", DouyuDanmaku.unescape("a@Ab@Sc"))
        assertEquals("没有转义", DouyuDanmaku.unescape("没有转义"))
    }

    @Test
    fun `带斜杠的弹幕不会被切成两半`() {
        // 服务端把正文里的 / 写成 @S：解析按 / 切段，这一段必须整段留在 txt 里
        val msg = "type@=chatmsg/nn@=某人/txt@=先@S再@S最后/cst@=123/"
        assertEquals("先@S再@S最后", DouyuDanmaku.field(msg, "txt"))
        assertEquals("先/再/最后", DouyuDanmaku.unescape(DouyuDanmaku.field(msg, "txt")))
    }

    @Test
    fun `escape 把分隔符转回去`() {
        assertEquals("a@Sb", DouyuDanmaku.escape("a/b"))
        assertEquals("a@Ab", DouyuDanmaku.escape("a@b"))
        // 先换 @ 再换 /，否则 / 换出来的 @S 里的 @ 会被二次转义
        assertEquals("a@Ab@Sc", DouyuDanmaku.escape("a@b/c"))
    }

    @Test
    fun `escape 之后能原样 unescape 回来`() {
        val raw = "带/斜杠和@艾特的弹幕"
        assertEquals(raw, DouyuDanmaku.unescape(DouyuDanmaku.escape(raw)))
    }
}
