package com.yanchi.music.data.source.decl

import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveEmoticon
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveQuality
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSort
import com.yanchi.music.data.model.LiveState
import com.yanchi.music.data.source.LiveSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配置源与手写源的**分工**判据。
 *
 * 这条最容易错的地方不在解析而在装配：`SourceRegistry.registerLive` 是按 id **整份替换**，
 * 所以「配置只写了列表」必须把取流/弹幕/关注/批量状态**转发**给同 id 的手写源，
 * 否则虎牙配一份 huya.json 就会把自己的取流、弹幕一起删掉，直播间只能开网页。
 * 这里用一个假手写源把每条转发都钉住，不需要联网。
 */
class DeclarativeLiveSourceTest {

    private val cfg: LiveConfig = LiveConfigParser.parse(
        """
        {
          "schema": 1,
          "id": "huya",
          "liveName": "虎牙直播（配置）",
          "nativePlay": false,
          "webUrl": "https://www.huya.com/${'$'}{roomId}",
          "recommend": { "url": "https://example.com/rec", "listPath": "data.list" }
        }
        """.trimIndent(),
    )

    /** 手写源：每个能力都有可辨认的返回值，转发没接上就会露出来 */
    private class FakeBase : LiveSource {
        override val id = "huya"
        override val liveName = "虎牙直播"
        override val nativePlay = true
        override val areaSorts = listOf(LiveSort.HOT)
        override val danmakuSendable = true
        override val danmakuMaxLen = 30

        var played: String? = null

        override suspend fun play(roomId: String, quality: String): LivePlay? {
            played = "$roomId/$quality"
            return LivePlay(url = "https://cdn/x.m3u8", format = "hls", qualities = emptyList())
        }

        override fun danmakuFlow(roomId: String): Flow<LiveDanmaku> = emptyFlow()

        override suspend fun sendDanmaku(roomId: String, text: String) =
            DanmakuSendResult.Ok

        override suspend fun emoticons(roomId: String) =
            listOf(LiveEmoticon(code = "doge", url = "https://e/doge.png", unique = "doge"))

        override suspend fun followed() = listOf(room("1"))
        override suspend fun setFollow(roomId: String, on: Boolean) = true
        override suspend fun state(roomId: String) = LiveState(liveStatus = LiveRoom.STATUS_ON)
        override suspend fun isLive(roomId: String) = true
        override suspend fun states(roomIds: List<String>) =
            roomIds.associateWith { LiveState(liveStatus = LiveRoom.STATUS_ON) }

        override fun webUrl(roomId: String) = "https://www.huya.com/$roomId"
    }

    private companion object {
        fun room(id: String) = LiveRoom(id = id, title = "房$id", sourceId = "huya")
    }

    @Test
    fun 配置管不着的能力全部转给同id手写源() = runBlocking {
        val base = FakeBase()
        val src = DeclarativeLiveSource(cfg, base)

        assertTrue("弹幕要转过去（配置表达不了长连接）", src.danmakuFlow("9") != null)
        assertTrue("发送能力跟着手写源", src.danmakuSendable)
        assertEquals(30, src.danmakuMaxLen)
        assertEquals(1, src.emoticons("9").size)
        assertEquals(listOf("1"), src.followed().map { it.id })
        assertTrue(src.setFollow("1", true))
        assertEquals(LiveRoom.STATUS_ON, src.state("1")?.liveStatus)
        assertEquals(true, src.isLive("1"))
        assertEquals(1, src.states(listOf("1")).size)
        assertEquals("https://www.huya.com/9", src.webUrl("9"))
        assertTrue("nativePlay 以真正能取流的那份为准", src.nativePlay)
        assertEquals("配置没写 areaSorts 时用上手写源的", listOf(LiveSort.HOT), src.areaSorts)
    }

    @Test
    fun 取流确实走了手写源而不是回空() = runBlocking {
        val base = FakeBase()
        val src = DeclarativeLiveSource(cfg, base)
        val play = src.play("9", "2")
        assertEquals("9/2", base.played)
        assertEquals("https://cdn/x.m3u8", play?.url)
    }

    @Test
    fun 没有同id手写源时不假装支持() = runBlocking {
        val src = DeclarativeLiveSource(cfg, base = null)

        assertNull("没手写源就没有取流", src.play("9"))
        assertNull("没手写源就没有弹幕层", src.danmakuFlow("9"))
        assertFalse("输入条不该出现", src.danmakuSendable)
        assertEquals(100, src.danmakuMaxLen)
        assertTrue(src.followed().isEmpty())
        assertFalse(src.setFollow("9", true))
        assertNull(src.state("9"))
        assertTrue(src.states(listOf("9")).isEmpty())
        assertTrue(src.emoticons("9").isEmpty())
        assertEquals(
            "网页兜底用配置里的模板",
            "https://www.huya.com/9",
            src.webUrl("9"),
        )
        assertFalse("配置写了 nativePlay=false，就照实说不能原生播", src.nativePlay)
    }

    @Test
    fun 列表能力由配置接管() {
        val src = DeclarativeLiveSource(cfg, FakeBase())
        assertEquals("huya", src.id)
        assertEquals("虎牙直播（配置）", src.liveName)
        assertFalse("配置里没有 search，就不该说能搜", src.searchable)
        assertFalse("配置里没有 areas，就不画分区 chip", src.hasAreas)
    }
}
