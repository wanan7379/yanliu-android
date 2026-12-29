package com.yanchi.music.data.source.huya

import com.yanchi.music.data.model.LiveRoom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 虎牙搜索条目解析。字段取自 **2026-12-29 真实响应**（`search.cdn.huya.com` → `response.3.docs[0]`），
 * 只留界面用得到的几个，别在测试里编一个接口给不出的形状。
 */
class HuyaSearchParseTest {

    private val src = HuyaLiveSource()

    private fun doc(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `真实条目映射成直播间`() {
        // 原样摘自已抓的响应：room_id/game_nick/game_imgUrl/game_total_count/gameName，game_roomName 为空串
        val room = src.parseSearchRoom(
            doc(
                """{"room_id":883174,"uid":1199512806789,"game_nick":"颜色-青帝",
                   "game_roomName":"","game_introduction":"青帝","gameName":"王者荣耀",
                   "game_imgUrl":"https://huyaimg.msstatic.com/avatar/1009/8c/x_180_135.jpg?1791471701",
                   "game_total_count":1071475,"screen_type":1,"liveSourceType":"0"}""",
            ),
        )!!
        assertEquals("883174", room.id)
        assertEquals("huya", room.sourceId)
        assertEquals("颜色-青帝", room.anchor)
        // game_roomName 空，标题落到 game_introduction
        assertEquals("青帝", room.title)
        assertEquals("王者荣耀", room.area)
        assertEquals(1_071_475L, room.online)
        assertEquals(LiveRoom.STATUS_ON, room.liveStatus)
        assertEquals(1199512806789L, room.uid)
    }

    @Test
    fun `连 introduction 都没有时标题不空`() {
        val room = src.parseSearchRoom(
            doc("""{"room_id":42,"game_nick":"某人","game_roomName":"","game_introduction":"","gameName":"英雄联盟"}"""),
        )!!
        assertEquals("英雄联盟 直播", room.title)
    }

    @Test
    fun `没有 room_id 的条目丢掉`() {
        assertNull(src.parseSearchRoom(doc("""{"game_nick":"某人","gameName":"英雄联盟"}""")))
        assertNull(src.parseSearchRoom(doc("""{"room_id":0,"game_nick":"某人"}""")))
    }
}
