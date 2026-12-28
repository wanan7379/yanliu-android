package com.yanchi.music.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本地关注表的序列化、key 与 LiveRoom 映射 */
class LiveFollowsTest {

    @Test
    fun `关注列表往返不丢字段`() {
        val list = listOf(
            LiveFollow(
                roomId = "123",
                sourceId = "bilibili",
                uid = 456L,
                anchor = "主播",
                title = "标题",
                cover = "https://c",
                avatar = "https://a",
                area = "网游",
                lastLiveAt = 1700000000000L,
                live = false,
            ),
            LiveFollow(roomId = "999", sourceId = "huya", live = null),
        )
        val raw = encodeFollowList(list)
        val back = decodeFollowList(raw)
        assertEquals(list, back)
        assertEquals("bilibili:123", back[0].key)
        assertEquals(false, back[0].live)
        assertNull(back[1].live)
    }

    @Test
    fun `空串和坏 JSON 回空列表`() {
        assertTrue(decodeFollowList(null).isEmpty())
        assertTrue(decodeFollowList("").isEmpty())
        assertTrue(decodeFollowList("   ").isEmpty())
        assertTrue(decodeFollowList("not json").isEmpty())
        assertTrue(decodeFollowList("{\"a\":1}").isEmpty())
    }

    @Test
    fun `过滤空 key 并按 key 去重`() {
        val raw = encodeFollowList(
            listOf(
                LiveFollow(roomId = "", sourceId = "bilibili"),
                LiveFollow(roomId = "1", sourceId = ""),
                LiveFollow(roomId = "1", sourceId = "bilibili", title = "先"),
                LiveFollow(roomId = "1", sourceId = "bilibili", title = "后"),
                LiveFollow(roomId = "1", sourceId = "huya", title = "另站"),
            ),
        )
        val back = decodeFollowList(raw)
        assertEquals(2, back.size)
        assertEquals("先", back[0].title)
        assertEquals("huya", back[1].sourceId)
    }

    @Test
    fun `toRoom 映射回 LiveRoom`() {
        val f = LiveFollow(
            roomId = "42",
            sourceId = "douyu",
            uid = 7L,
            anchor = "主播",
            title = "标题",
            cover = "https://c",
            avatar = "https://a",
            area = "娱乐",
        )
        val r = f.toRoom()
        assertEquals("42", r.id)
        assertEquals("douyu", r.sourceId)
        assertEquals(7L, r.uid)
        assertEquals("主播", r.anchor)
        assertEquals("标题", r.title)
        assertEquals("https://c", r.cover)
        assertEquals("https://a", r.avatar)
        assertEquals("娱乐", r.area)
        assertEquals("", r.liveStatus)
        assertEquals(0L, r.startedAt)
    }

    @Test
    fun `liveStatus 和 startedAt 往返_老 JSON 缺字段回默认值`() {
        val list = listOf(
            LiveFollow(
                roomId = "1",
                sourceId = "bilibili",
                liveStatus = "ON",
                startedAt = 1798459087000L,
            ),
        )
        val back = decodeFollowList(encodeFollowList(list))
        assertEquals("ON", back[0].liveStatus)
        assertEquals(1798459087000L, back[0].startedAt)

        val legacy = decodeFollowList(
            """[{"roomId":"2","sourceId":"huya","anchor":"老数据"}]""",
        )
        assertEquals(1, legacy.size)
        assertEquals("", legacy[0].liveStatus)
        assertEquals(0L, legacy[0].startedAt)
        assertEquals(null, legacy[0].live)
    }

    @Test
    fun `toRoom 旧 live 布尔兜底出 ON OFF_有 liveStatus 时原样保留`() {
        val on = LiveFollow(roomId = "1", live = true).toRoom()
        val off = LiveFollow(roomId = "2", live = false).toRoom()
        val unknown = LiveFollow(roomId = "3", live = null).toRoom()
        val round = LiveFollow(roomId = "4", live = false, liveStatus = "ROUND", startedAt = 5L).toRoom()
        assertEquals("ON", on.liveStatus)
        assertEquals("OFF", off.liveStatus)
        assertEquals("", unknown.liveStatus)
        assertEquals("ROUND", round.liveStatus)
        assertEquals(5L, round.startedAt)
    }
}
