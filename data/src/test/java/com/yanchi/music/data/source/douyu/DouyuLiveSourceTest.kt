package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.LiveRoom
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 斗鱼 betard 状态解析（纯解析，不联网） */
class DouyuLiveSourceTest {

    private fun obj(json: String) = AppJson.parseToJsonElement(json).jsonObject

    @Test
    fun `show_status 1 在播_show_time 秒转毫秒`() {
        val st = DouyuLiveSource().parseBetardState(
            obj("""{"show_status":1,"show_time":1743474650,"end_time":1823017537}"""),
        )
        assertEquals(LiveRoom.STATUS_ON, st.liveStatus)
        assertEquals(1743474650000L, st.startedAt)
        assertEquals(0L, st.online)
        assertEquals(true, st.isLive)
    }

    @Test
    fun `show_status 0 未开播 2 轮播 其它未知`() {
        val src = DouyuLiveSource()
        assertEquals(LiveRoom.STATUS_OFF, src.parseBetardState(obj("""{"show_status":0}""")).liveStatus)
        val round = src.parseBetardState(obj("""{"show_status":2,"show_time":1743474650}"""))
        assertEquals(LiveRoom.STATUS_ROUND, round.liveStatus)
        assertEquals(0L, round.startedAt)
        assertEquals(false, round.isLive)
        val unknown = src.parseBetardState(obj("""{}"""))
        assertEquals("", unknown.liveStatus)
        assertEquals(null, unknown.isLive)
        assertEquals(0L, src.parseBetardState(obj("""{"show_status":1,"show_time":0}""")).startedAt)
    }

    @Test
    fun `分区排序没探到_不声明假排序`() {
        assertTrue(DouyuLiveSource().areaSorts.isEmpty())
    }
}
