package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSort
import kotlinx.coroutines.runBlocking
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

    /**
     * 12-28 那条断言是「没探到排序就不声明」，当时只试了 web 那几条路；
     * 12-30 实测移动端 `api/room/list` 的 `sort=hot` 真的按热度降序，所以改为必须声明。
     */
    @Test
    fun `分区排序 sort=hot 实测有效_要声明人气排序`() {
        val sorts = DouyuLiveSource().areaSorts
        assertTrue(sorts.isNotEmpty())
        assertTrue(sorts.contains(LiveSort.HOT))
    }

    @Test
    fun `批量状态没有房间可问时不打网络`() = runBlocking {
        // 空 / 全空白直接回空：这一条不联网也能断言（真有房间时是逐条 betard，见 states 的注释）
        val src = DouyuLiveSource()
        assertTrue(src.states(emptyList()).isEmpty())
        assertTrue(src.states(listOf("", "  ")).isEmpty())
    }

    @Test
    fun `人气字符串换算_万与亿与纯数字与脏值`() {
        val src = DouyuLiveSource()
        assertEquals(4264000L, src.hotValue("426.4万"))
        assertEquals(120000000L, src.hotValue("1.2亿"))
        assertEquals(888L, src.hotValue("888"))
        assertEquals(0L, src.hotValue(null))
        assertEquals(0L, src.hotValue(""))
        assertEquals(0L, src.hotValue("--"))
        assertEquals(0L, src.hotValue("万"))
    }
}
