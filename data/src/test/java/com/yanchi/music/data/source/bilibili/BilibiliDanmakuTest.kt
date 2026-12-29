package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.DanmakuSendResult
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站直播弹幕：历史回包解析 + 发送结果码映射。
 *
 * 只跑纯函数，不打网络。历史样本照 2026-12-29 宿主机真实回包裁剪（`data.room` / `data.admin`），
 * 真发弹幕要账号授权，宿主机不试 —— 所以 `msg/send` 只用 [BilibiliDanmaku.mapSendCode] 钉映射。
 */
class BilibiliDanmakuTest {

    private fun obj(json: String) = AppJson.parseToJsonElement(json).jsonObject

    @Test
    fun `historyUrl 带上 roomid 与 room_type`() {
        assertEquals(
            "https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=3990387&room_type=0",
            BilibiliDanmaku.historyUrl("3990387"),
        )
    }

    @Test
    fun `历史弹幕合并 room 与 admin 并按时间升序`() {
        val root = obj(
            """
            {
              "code": 0,
              "data": {
                "room": [
                  {"text": "第二条", "nickname": "乙", "timeline": "2026-12-29 10:28:37"},
                  {"text": "第一条", "nickname": "甲", "timeline": "2026-12-29 10:28:30"},
                  {"text": "   ", "nickname": "丙", "timeline": "2026-12-29 10:28:40"}
                ],
                "admin": [
                  {"text": "房管说", "nickname": "房管", "timeline": "2026-12-28 23:14:39", "isadmin": 1}
                ]
              }
            }
            """.trimIndent(),
        )
        val list = BilibiliDanmaku.parseHistory(root)
        assertEquals(3, list.size)
        assertEquals(listOf("房管说", "第一条", "第二条"), list.map { it.text })
        assertEquals(listOf("房管", "甲", "乙"), list.map { it.user })
        // 2026-12-29 10:28:30 北京时间 = 1798511310000
        assertEquals(1798511310000L, list[1].at)
    }

    @Test
    fun `历史弹幕时间非法时排到最后而不是插进首屏`() {
        val root = obj(
            """
            {"data":{"room":[
              {"text":"没时间","nickname":"甲","timeline":"0000-00-00 00:00:00"},
              {"text":"有时间","nickname":"乙","timeline":"2026-12-29 10:28:30"}
            ]}}
            """.trimIndent(),
        )
        val list = BilibiliDanmaku.parseHistory(root)
        assertEquals(listOf("有时间", "没时间"), list.map { it.text })
        assertEquals(0L, list[1].at)
    }

    @Test
    fun `历史回包没有 data 或空数组都回空`() {
        assertEquals(0, BilibiliDanmaku.parseHistory(obj("""{"code":0}""")).size)
        assertEquals(0, BilibiliDanmaku.parseHistory(obj("""{"data":{"room":[],"admin":[]}}""")).size)
    }

    @Test
    fun `发送结果码映射到人话`() {
        assertEquals(DanmakuSendResult.Ok, BilibiliDanmaku.mapSendCode(0, null))
        assertTrue(BilibiliDanmaku.mapSendCode(-101, "账号未登录").let {
            it is DanmakuSendResult.Failed && it.message.contains("未登录")
        })
        assertTrue(BilibiliDanmaku.mapSendCode(-111, null).let {
            it is DanmakuSendResult.Failed && it.message.contains("CSRF")
        })
        assertTrue(BilibiliDanmaku.mapSendCode(1003212, null).let {
            it is DanmakuSendResult.Failed && it.message.contains("太长")
        })
        assertTrue(BilibiliDanmaku.mapSendCode(10031, null).let {
            it is DanmakuSendResult.Failed && it.message.contains("太快")
        })
        // 未知码：用服务端原话；没有原话就带上 code，别给一句没信息的「发送失败」
        assertEquals(
            "主播已设置禁言",
            (BilibiliDanmaku.mapSendCode(12345, "主播已设置禁言") as DanmakuSendResult.Failed).message,
        )
        assertEquals(
            "发送失败（code=12345）",
            (BilibiliDanmaku.mapSendCode(12345, "") as DanmakuSendResult.Failed).message,
        )
    }

    // ---------- 平台表情（样本取自 2026-12-29 真实 GetEmoticons 回包，字段名逐字保留） ----------

    private val emotSample = """
        {"code":0,"message":"0","ttl":1,"data":{"fans_brand":1,"purchase_url":null,"data":[
          {"pkg_name":"emoji","pkg_type":3,"emoticons":[
            {"emoji":"[dog]","url":"http://i0.hdslb.com/bfs/live/4428c.png","emoticon_unique":"emoji_208"},
            {"emoji":"[大笑]","url":"http://i0.hdslb.com/bfs/live/laugh.png","emoticon_unique":"emoji_229"},
            {"emoji":"没有方括号","url":"http://i0.hdslb.com/bfs/live/x.png","emoticon_unique":"emoji_x"},
            {"emoji":"[缺键]","url":"http://i0.hdslb.com/bfs/live/y.png","emoticon_unique":""},
            {"emoji":"[无图]","url":"","emoticon_unique":"emoji_z"}
          ]},
          {"pkg_name":"通用表情","pkg_type":1,"emoticons":[
            {"emoji":"啊","url":"http://i0.hdslb.com/bfs/live/a.png","emoticon_unique":"official_331"}
          ]},
          {"pkg_name":"房间专属表情","pkg_type":2,"emoticons":[
            {"emoji":"你已急哭","url":"http://i0.hdslb.com/bfs/live/b.jpg","emoticon_unique":"room_1_2"}
          ]}
        ]}}
    """.trimIndent()

    @Test
    fun `表情只收 pkg_type=3 的方括号码，并统一成 https`() {
        val list = BilibiliDanmaku.parseEmoticons(obj(emotSample))
        assertEquals(listOf("[dog]", "[大笑]"), list.map { it.code })
        assertEquals("emoji_208", list[0].unique)
        assertEquals("https://i0.hdslb.com/bfs/live/4428c.png", list[0].url)
    }

    @Test
    fun `表情缺 unique 或没有图就不进表`() {
        val codes = BilibiliDanmaku.parseEmoticons(obj(emotSample)).map { it.code }
        assertFalse(codes.contains("[缺键]"))
        assertFalse(codes.contains("[无图]"))
        assertFalse(codes.contains("没有方括号"))
    }

    @Test
    fun `表情回包是空 data 时返回空表而不是抛`() {
        assertEquals(emptyList<Any>(), BilibiliDanmaku.parseEmoticons(obj("""{"code":500,"data":{"data":[]}}""")))
        assertEquals(emptyList<Any>(), BilibiliDanmaku.parseEmoticons(obj("""{"code":0}""")))
    }
}
