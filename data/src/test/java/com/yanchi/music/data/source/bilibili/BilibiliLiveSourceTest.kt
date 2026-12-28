package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveSort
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
        assertEquals("", room.liveStatus)
        assertEquals(0L, room.startedAt)
    }

    @Test
    fun `关注列表带 live_status 映射状态_真实回包没有 online 和 live_time`() {
        val src = BilibiliLiveSource()
        val on = src.parseFollowedRoom(
            obj(
                """
                {
                  "roomid": 164725, "uid": 8455326, "uname": "主播", "title": "自习室",
                  "face": "https://i0.hdslb.com/face.jpg",
                  "room_cover": "https://i0.hdslb.com/cover.jpg",
                  "area_name_v2": "自习室", "live_status": 1, "record_live_time": 0
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(LiveRoom.STATUS_ON, on.liveStatus)
        assertEquals(0L, on.online)
        assertEquals(0L, on.startedAt)
        assertEquals(
            LiveRoom.STATUS_OFF,
            src.parseFollowedRoom(obj("""{"roomid":2,"title":"t","live_status":0}"""))!!.liveStatus,
        )
        assertEquals(
            LiveRoom.STATUS_ROUND,
            src.parseFollowedRoom(obj("""{"roomid":3,"title":"t","live_status":2}"""))!!.liveStatus,
        )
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

    @Test
    fun `statusOf 映射 ON OFF ROUND 未知回空串`() {
        val src = BilibiliLiveSource()
        assertEquals(LiveRoom.STATUS_ON, src.statusOf(1))
        assertEquals(LiveRoom.STATUS_OFF, src.statusOf(0))
        assertEquals(LiveRoom.STATUS_ROUND, src.statusOf(2))
        assertEquals("", src.statusOf(null))
        assertEquals("", src.statusOf(3))
    }

    @Test
    fun `parseLiveTime 按北京时间解析_全零与非法串回 0`() {
        val src = BilibiliLiveSource()
        assertEquals(1798459087000L, src.parseLiveTime("2026-12-28 19:58:07"))
        assertEquals(0L, src.parseLiveTime("0000-00-00 00:00:00"))
        assertEquals(0L, src.parseLiveTime(null))
        assertEquals(0L, src.parseLiveTime(""))
        assertEquals(0L, src.parseLiveTime("2026-12-28"))
        assertEquals(0L, src.parseLiveTime("not a time"))
    }

    @Test
    fun `parseRoomBase 取 live_status live_time online`() {
        val src = BilibiliLiveSource()
        val on = src.parseRoomBase(
            obj("""{"live_status":1,"live_time":"2026-12-28 19:58:07","online":260070}"""),
        )
        assertEquals(LiveRoom.STATUS_ON, on.liveStatus)
        assertEquals(1798459087000L, on.startedAt)
        assertEquals(260070L, on.online)
        assertEquals(true, on.isLive)

        val off = src.parseRoomBase(obj("""{"live_status":0,"live_time":"0000-00-00 00:00:00","online":0}"""))
        assertEquals(LiveRoom.STATUS_OFF, off.liveStatus)
        assertEquals(0L, off.startedAt)
        assertEquals(false, off.isLive)

        val round = src.parseRoomBase(obj("""{"live_status":2,"live_time":"2026-12-28 19:58:07"}"""))
        assertEquals(LiveRoom.STATUS_ROUND, round.liveStatus)
        assertEquals(0L, round.startedAt)
        assertEquals(false, round.isLive)

        val unknown = src.parseRoomBase(obj("""{}"""))
        assertEquals("", unknown.liveStatus)
        assertNull(unknown.isLive)
    }

    @Test
    fun `分区排序键映射_人气online_最新live_time_其它回落人气`() {
        val src = BilibiliLiveSource()
        assertEquals("online", src.areaSortType(LiveSort.HOT))
        assertEquals("live_time", src.areaSortType(LiveSort.LATEST))
        assertEquals("online", src.areaSortType(""))
        assertEquals("online", src.areaSortType("unknown"))
        assertEquals(listOf(LiveSort.HOT, LiveSort.LATEST), src.areaSorts)
    }

    @Test
    fun `areaRoomsUrl 按排序键拼 sort_type 并限制每页上限30`() {
        val src = BilibiliLiveSource()
        assertEquals(
            "https://api.live.bilibili.com/room/v3/area/getRoomList" +
                "?platform=web&parent_area_id=2&area_id=86&sort_type=live_time&page=1&page_size=30",
            src.areaRoomsUrl("2", "86", 0, 30, LiveSort.LATEST),
        )
        assertEquals(
            "https://api.live.bilibili.com/room/v3/area/getRoomList" +
                "?platform=web&parent_area_id=2&area_id=0&sort_type=online&page=3&page_size=30",
            src.areaRoomsUrl("2", "", 2, 99, LiveSort.HOT),
        )
    }
}
