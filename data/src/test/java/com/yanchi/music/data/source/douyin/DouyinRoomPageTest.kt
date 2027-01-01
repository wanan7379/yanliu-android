package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 房间页 SSR 的解析。
 *
 * 样本按 2027-01-01 实抓的那页裁：`roomStore` 先出现一次（`roomInfo` 是空对象），
 * 第二处才是真数据；未登录页里 JSON 整段被转义成 `\"`。
 */
class DouyinRoomPageTest {

    private val escaped = """
        <script>self.__pace_f.push([1,"{\"roomStore\":{\"roomInfo\":{},\"liveStatus\":\"normal\"}}"])</script>
        <script>self.__pace_f.push([1,"{\"roomStore\":{\"roomInfo\":{\"room\":{\"id_str\":\"7725865358854622002\",\"status\":2,\"status_str\":\"2\",\"title\":\"万场大师女盲僧 {顶级}\",\"user_count_str\":\"500+\",\"owner\":{\"id_str\":\"93111009904\",\"nickname\":\"若若\"},\"cover\":{\"url_list\":[\"https://p11/cover.jpg\"]},\"room_view_stats\":{\"display_value\":1234},\"stream_url\":{\"default_resolution\":\"HD1\",\"flv_pull_url\":{\"FULL_HD1\":\"http://pull-flv/1.flv\",\"HD1\":\"http://pull-flv/2.flv\"},\"hls_pull_url_map\":{\"FULL_HD1\":\"http://pull-hls/1.m3u8\",\"HD1\":\"http://pull-hls/2.m3u8\"}}}}}"])</script>
    """.trimIndent()

    @Test
    fun `转义页里取到 roomInfo_room 且跳过空壳`() {
        val room = DouyinRoomPage.roomOf(escaped)
        assertNotNull(room)
        assertEquals("7725865358854622002", room!!["id_str"]!!.jsonPrimitive.content)
        assertEquals(2, room["status"]!!.jsonPrimitive.content.toInt())
        // 标题里的花括号不能被括号配对切坏
        assertEquals("万场大师女盲僧 {顶级}", room["title"]!!.jsonPrimitive.content)
    }

    @Test
    fun `取到的房间对象能直接喂给现有解析器`() {
        val room = DouyinRoomPage.roomOf(escaped)!!
        val src = DouyinLiveSource()
        assertEquals(setOf("FULL_HD1", "HD1"), src.hlsMap(room).keys)
        assertEquals(setOf("FULL_HD1", "HD1"), src.flvMap(room).keys)
        assertEquals(1234L, src.onlineOf(room))
        assertEquals(com.yanchi.music.data.model.LiveRoom.STATUS_ON, src.stateOf(room).liveStatus)
    }

    @Test
    fun `明文页 与 无数据页`() {
        val plain = """{"roomStore":{"roomInfo":{"room":{"id_str":"1","status":2}}}}"""
        assertEquals("1", DouyinRoomPage.roomOf(plain)!!["id_str"]!!.jsonPrimitive.content)
        // 只有空壳：不能拿空对象冒充拿到
        assertNull(DouyinRoomPage.roomOf("""{"roomStore":{"roomInfo":{}}}"""))
        assertNull(DouyinRoomPage.roomOf(""))
        assertNull(DouyinRoomPage.roomOf("<html>壳页</html>"))
    }

    @Test
    fun `括号配对遇到字符串里的花括号与转义引号不提前收尾`() {
        val text = """x{"a":"} {","b":{"c":1}}y"""
        val start = text.indexOf('{')
        assertEquals("""{"a":"} {","b":{"c":1}}""", DouyinRoomPage.braceBlock(text, start))
        assertNull(DouyinRoomPage.braceBlock("nope", 0))
        assertNull(DouyinRoomPage.braceBlock("{\"a\":1", 0))
    }

    @Test
    fun `页面数据是真 JSON 对象可直接 parse`() {
        val room = DouyinRoomPage.roomOf(escaped)!!
        assertTrue(room["stream_url"]?.let { AppJson.parseToJsonElement(it.toString()).jsonObject } != null)
    }
}
