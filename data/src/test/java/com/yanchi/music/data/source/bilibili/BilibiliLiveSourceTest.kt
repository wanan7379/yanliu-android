package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** B 站直播关注列表解析与在播状态映射（纯解析，不联网） */
class BilibiliLiveSourceTest {

    private fun obj(json: String) = AppJson.parseToJsonElement(json).jsonObject

    @Test
    fun `关注列表一条映射到 LiveRoom`() {
        val o = obj(
            """
            {
              "roomid": 123456,
              "uid": 789,
              "uname": "主播甲",
              "title": "标题乙",
              "face": "//i0.hdslb.com/face.jpg",
              "room_cover": "https://i0.hdslb.com/cover.jpg",
              "area_name_v2": "英雄联盟",
              "online": 1000
            }
            """.trimIndent(),
        )
        val room = BilibiliLiveSource().parseFollowedRoom(o)
        assertNotNull(room)
        assertEquals("123456", room!!.id)
        assertEquals(789L, room.uid)
        assertEquals("主播甲", room.anchor)
        assertEquals("标题乙", room.title)
        assertEquals("https://i0.hdslb.com/face.jpg", room.avatar)
        assertEquals("https://i0.hdslb.com/cover.jpg", room.cover)
        assertEquals("英雄联盟", room.area)
        assertEquals(1000L, room.online)
        assertEquals("bilibili", room.sourceId)
    }

    @Test
    fun `缺少或非法 roomid 返回 null`() {
        val src = BilibiliLiveSource()
        assertNull(src.parseFollowedRoom(obj("""{"uid":1,"uname":"a"}""")))
        assertNull(src.parseFollowedRoom(obj("""{"roomid":0}""")))
        assertNull(src.parseFollowedRoom(obj("""{"roomid":-5}""")))
    }

    @Test
    fun `live_status 映射 1 在播 0 和 2 不在播 其它未知`() {
        val src = BilibiliLiveSource()
        assertEquals(true, src.mapLiveStatus(1))
        assertEquals(false, src.mapLiveStatus(0))
        assertEquals(false, src.mapLiveStatus(2))
        assertNull(src.mapLiveStatus(null))
        assertNull(src.mapLiveStatus(3))
    }
}
