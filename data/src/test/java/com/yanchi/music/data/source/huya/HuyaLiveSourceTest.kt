package com.yanchi.music.data.source.huya

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.LiveRoom
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 虎牙 profileRoom 状态解析（纯解析，不联网） */
class HuyaLiveSourceTest {

    private fun obj(json: String) = AppJson.parseToJsonElement(json).jsonObject

    @Test
    fun `在播 ON 带开播时间秒转毫秒和人气`() {
        val st = HuyaLiveSource().parseProfileState(
            obj(
                """
                {
                  "liveStatus": "ON",
                  "realLiveStatus": "ON",
                  "liveData": { "startTime": 1798472571, "totalCount": 2045262 }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(LiveRoom.STATUS_ON, st.liveStatus)
        assertEquals(1798472571000L, st.startedAt)
        assertEquals(2045262L, st.online)
        assertEquals(true, st.isLive)
    }

    @Test
    fun `OFF 只回状态_开播时间清零`() {
        val st = HuyaLiveSource().parseProfileState(
            obj("""{"liveStatus":"OFF","liveData":{"startTime":1798472571,"totalCount":0}}"""),
        )
        assertEquals(LiveRoom.STATUS_OFF, st.liveStatus)
        assertEquals(0L, st.startedAt)
        assertEquals(false, st.isLive)
    }

    @Test
    fun `未知状态回空串`() {
        val st = HuyaLiveSource().parseProfileState(obj("""{"liveStatus":"MAYBE"}"""))
        assertEquals("", st.liveStatus)
        assertEquals(0L, st.startedAt)
        assertEquals(null, st.isLive)
    }

    @Test
    fun `分区排序没探到_不声明假排序`() {
        assertTrue(HuyaLiveSource().areaSorts.isEmpty())
    }
}
