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

    @Test
    fun `线路探测日志说清失败原因_L15`() {
        // 403 且回包没读：只写状态码
        assertEquals("HTTP 403", HuyaLiveSource.LineProbe(403, false, "").explain())
        // 200 但不是 m3u8：带字节数与开头 40 字，能看出是不是被换了内容
        assertEquals(
            "HTTP 200 但不是 m3u8（31 字节 <html><head><title>404</title>）",
            HuyaLiveSource.LineProbe(200, false, "31 字节 <html><head><title>404</title>").explain(),
        )
        // 200 但空回包：不能写成「0 字节」以外的空括号
        assertEquals("HTTP 200 但不是 m3u8（0 字节）", HuyaLiveSource.LineProbe(200, false, "").explain())
        // 通过：只写状态码
        assertEquals("HTTP 200", HuyaLiveSource.LineProbe(200, true, "").explain())
        // 没拿到响应（超时/连不上）：写异常类型与原话
        assertEquals(
            "SocketTimeoutException timeout",
            HuyaLiveSource.LineProbe(0, false, "SocketTimeoutException timeout").explain(),
        )
    }
}
