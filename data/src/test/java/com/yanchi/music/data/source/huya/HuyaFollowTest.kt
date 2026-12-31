package com.yanchi.music.data.source.huya

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 虎牙订阅（＝关注主播）的纯解析。
 *
 * 回包样本按**实测到的形状**裁：未登录时 `subscribeList` 只回 `{"status":1401,"message":"未登录！"}`，
 * 成功回包没有样本（手上没虎牙登录态），所以这里只钉住两件事：认不出的形状**必须回空**、
 * 没有房间号的条目**不许冒充房间**。
 */
class HuyaFollowTest {

    @Test
    fun `未登录 1401 回空`() {
        assertTrue(HuyaFollow.parseList("""{"status":1401,"message":"未登录！"}""").isEmpty())
    }

    @Test
    fun `非 JSON 回空不抛`() {
        assertTrue(HuyaFollow.parseList("<html>nginx</html>").isEmpty())
        assertTrue(HuyaFollow.parseList("").isEmpty())
    }

    @Test
    fun `status 200 时按别名取房间号 没有房间号的条目丢掉`() {
        val body = """
            {"status":200,"data":{"total":3,"list":[
              {"lProfileRoom":11342412,"lUid":1394575534,"sNick":"周星星","sRoomName":"星爷经典",
               "sGameFullName":"英雄联盟","sAvatar180":"https://a/av.jpg","sScreenshot":"https://a/sc.jpg",
               "lTotalCount":215085},
              {"lUid":999,"sNick":"只有 uid 的主播"},
              {"lProfileRoom":196121,"lUid":888,"sNick":"另一个人","sIntroduction":"简介当标题"}
            ]}}
        """.trimIndent()
        val rooms = HuyaFollow.parseList(body)
        assertEquals(listOf("11342412", "196121"), rooms.map { it.id })
        val first = rooms[0]
        assertEquals(1394575534L, first.uid)
        assertEquals("周星星", first.anchor)
        assertEquals("星爷经典", first.title)
        assertEquals("英雄联盟", first.area)
        assertEquals(215085L, first.online)
        assertEquals("https://a/sc.jpg", first.cover)
        assertEquals("huya", first.sourceId)
        // 字段名没样本的方向：状态照实留空，不当未开播
        assertEquals("", first.liveStatus)
        // 标题缺失时回落简介
        assertEquals("简介当标题", rooms[1].title)
    }

    @Test
    fun `data 直接是数组也认`() {
        val body = """{"status":200,"data":[{"profileRoom":"123","nick":"甲","roomName":"播"}]}"""
        assertEquals(listOf("123"), HuyaFollow.parseList(body).map { it.id })
    }

    @Test
    fun `result 0 才是成功 904 是未登录`() {
        assertEquals(0, HuyaFollow.parseResult("""{"result":0}"""))
        assertEquals(904, HuyaFollow.parseResult("""{"result":904}"""))
        assertEquals(-1, HuyaFollow.parseResult("not supported function"))
        assertEquals(-1, HuyaFollow.parseResult(""))
    }
}
