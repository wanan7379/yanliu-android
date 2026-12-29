package com.yanchi.music.data.live

import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveSort
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 直播列表的展示顺序：**正在开播的排前面**。
 *
 * 站方按人气排，人气高的老房里有一批「轮播」（主播下播后循环放录播，`live_status=2`），
 * 站方基本不给实时流 —— 排在最前面，点进去就是一片网页兜底，所以要把它们沉下去。
 * 只改顺序，不删房间。
 */
class LiveOrderTest {

    private fun room(id: String, status: String, online: Long = 0L) = LiveRoom(
        id = id,
        sourceId = "bilibili",
        title = "房$id",
        liveStatus = status,
        online = online,
    )

    @Test
    fun `开播的排在轮播和未开播前面`() {
        val input = listOf(
            room("1", LiveRoom.STATUS_ROUND, 90_000),
            room("2", LiveRoom.STATUS_OFF),
            room("3", LiveRoom.STATUS_ON, 10),
        )
        val out = LiveHub.displayOrder(input).map { it.id }
        assertEquals(listOf("3", "1", "2"), out)
    }

    @Test
    fun `状态未知按在播看待，排轮播前面`() {
        // 列表接口只回在播房时 liveStatus 留空，不能把它当成未开播沉到底
        val input = listOf(
            room("r", LiveRoom.STATUS_ROUND),
            room("u", ""),
            room("o", LiveRoom.STATUS_ON),
        )
        assertEquals(listOf("o", "u", "r"), LiveHub.displayOrder(input).map { it.id })
    }

    @Test
    fun `同一档里保持站方给的顺序`() {
        val input = listOf(
            room("a", LiveRoom.STATUS_ON, 1),
            room("b", LiveRoom.STATUS_ON, 999_999),
            room("c", LiveRoom.STATUS_ON, 5),
        )
        assertEquals(listOf("a", "b", "c"), LiveHub.displayOrder(input).map { it.id })
    }

    @Test
    fun `不增不删，只换顺序`() {
        val input = listOf(
            room("1", LiveRoom.STATUS_ROUND),
            room("2", ""),
            room("3", LiveRoom.STATUS_OFF),
            room("4", LiveRoom.STATUS_ON),
        )
        val out = LiveHub.displayOrder(input)
        assertEquals(input.size, out.size)
        assertEquals(input.map { it.id }.toSet(), out.map { it.id }.toSet())
        // 排序不该动排序字段以外的内容
        assertEquals(input.map { it.online }.toSet(), out.map { it.online }.toSet())
        // LiveSort 只是被这个测试顺手引一下，确保直播排序常量在 data 层仍可被引用
        assertEquals("hot", LiveSort.HOT)
    }
}
