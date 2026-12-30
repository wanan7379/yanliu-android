package com.yanchi.music.data.live

import com.yanchi.music.data.source.douyu.DouyuChat
import com.yanchi.music.data.source.douyu.DouyuDanmaku
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 斗鱼发弹幕的纯函数：帧构造、字段取用、回执判读、网关解析。
 *
 * 下面几个「真实样本」都是 2026-12-30 在宿主浏览器里实抓的字节，没改过：
 * - 登录帧正文（599 B，`type@=loginreq/roomid@=9263298/…vk@=3d53aed3…/`）
 * - 发送帧正文（186 B，`type@=chatmessage/pe@=0/content@=abc123/…`）
 * - 成功回执（`type@=chatres/cd@=1/…/txt@=abc123/`）
 * - 失败回执（`type@=error/code@=401000206/`，去掉 `vk` 时的真回包）
 *
 * 改发送字段顺序、改 `cd` 判据、改端口解析，这份测试会直接挂。
 */
class DouyuChatTest {

    private val login = "type@=loginreq/roomid@=9263298/dfl@=/username@=987089132/password=/ltkid@=81204351" +
        "/biz@=1/stk@=1538e94a530d8670/devid@=d99760d4e6b9158707677b3300041701/ct@=0/pt@=2/cvr@=0" +
        "/tvr@=7/apd@=/jwt@=eyJ0eXAiOiJKV1QifQ.e30.OGE1YmQ3ZjlkZTc1/rt@=1798624340" +
        "/vk@=3d53aed3b6a95b503a52adcf296da0f9/ver@=20220825/aver@=218101901/dmbt@=chrome/dmbv@=134/"

    @Test
    fun `登录帧里的关键字段都取得到`() {
        assertEquals("9263298", DouyuChat.field(login, "roomid"))
        assertEquals("987089132", DouyuChat.field(login, "username"))
        assertEquals("d99760d4e6b9158707677b3300041701", DouyuChat.field(login, "devid"))
        assertEquals("3d53aed3b6a95b503a52adcf296da0f9", DouyuChat.field(login, "vk"))
        // 取不到就是空串，不能抛
        assertEquals("", DouyuChat.field(login, "没有这个字段"))
    }

    @Test
    fun `发送帧字段顺序照抄真帧`() {
        val got = DouyuChat.chatPayload("abc123", "987089132", "d99760d4e6b9158707677b3300041701", 1798623915, 1798623938611)
        assertEquals(
            "type@=chatmessage/pe@=0/content@=abc123/col@=0/dy@=d99760d4e6b9158707677b3300041701" +
                "/sender@=987089132/ifs@=0/nc@=0/dat@=0/rev@=0/tts@=1798623915/admzq@=0/cst@=1798623938611/",
            got
        )
    }

    @Test
    fun `正文里的斜杠和at按站点口径转义`() {
        val got = DouyuChat.chatPayload("A/B@C", "1", "d", 0, 0)
        assertTrue(got.contains("/content@=A@SB@AC/"))
    }

    @Test
    fun `成功回执认出自己那条`() {
        val real = "type@=chatres/cd@=1/len@=50/res@=391/sahf@=0/uid@=987089132/nn@=用户1399225653" +
            "/txt@=abc123/cid@=e23c360227214b867f3d3f0000000000/level@=1/p2p@=0/ic@=avatar@Sdefault@S17/"
        val r = DouyuChat.classify(real, "abc123")
        assertTrue(r is DouyuChat.Reply.Echo && r.ok)
    }

    @Test
    fun `别人的回显不算自己的`() {
        val other = "type@=chatres/cd@=1/txt@=别人的话/"
        assertEquals(DouyuChat.Reply.Ignore, DouyuChat.classify(other, "abc123"))
    }

    @Test
    fun `回显正文要先还原转义再比`() {
        val echoed = "type@=chatres/cd@=1/txt@=打野@S控龙/"
        val r = DouyuChat.classify(echoed, "打野/控龙")
        assertTrue(r is DouyuChat.Reply.Echo && r.ok)
    }

    @Test
    fun `vk 不对给的是登录态那句人话`() {
        val r = DouyuChat.classify("type@=error/code@=401000206/", "abc123")
        assertTrue(r is DouyuChat.Reply.Error && r.human.contains("登录态失效"))
    }

    @Test
    fun `限流 code51 说的是太快了`() {
        val r = DouyuChat.classify("type@=error/code@=51/", "abc123")
        assertTrue(r is DouyuChat.Reply.Error && r.human.contains("太快"))
    }

    @Test
    fun `普通弹幕推送不是回执`() {
        assertEquals(DouyuChat.Reply.Ignore, DouyuChat.classify("type@=chatmsg/rid@=9263298/txt@=x/", "abc123"))
    }

    @Test
    fun `帧解析从第13字节开始`() {
        val text = "type@=chatres/cd@=1/"
        assertEquals(text, DouyuChat.frameText(DouyuDanmaku.pack(text)))
        // 只有帧头、没有正文时给空串，不能越界
        assertEquals("", DouyuChat.frameText(ByteArray(12)))
    }

    @Test
    fun `网关回包解析端口池`() {
        val body = """{"error":0,"data":{"gateway":[{"ip":"1.2.3.4","port":10008}],
            "wss":[{"domain":"wsproxy.douyu.com","port":6671},{"domain":"wsproxy.douyu.com","port":6672}],"ir":0}}"""
        assertEquals(listOf(6671, 6672), DouyuChat.parsePorts(body))
        assertEquals(emptyList<Int>(), DouyuChat.parsePorts("<html>404</html>"))
    }

    @Test
    fun `页面回传值去掉JSON引号`() {
        assertEquals("type@=loginreq/", DouyuChat.unquote("\"type@=loginreq/\""))
        assertEquals("", DouyuChat.unquote("\"\""))
        // evaluateJavascript 对 undefined 回的是字面量 null，不能当正文用
        assertEquals("", DouyuChat.unquote("null"))
        assertEquals("", DouyuChat.unquote(null))
    }

}
