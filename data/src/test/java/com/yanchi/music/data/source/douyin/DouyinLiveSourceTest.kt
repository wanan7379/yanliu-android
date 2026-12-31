package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.LiveRoom
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抖音直播源：URL 指纹、feed/enter 解析、状态与档位选择。
 *
 * 全部是纯函数（URL 拼接 + JSON 解析 + 选档），不打网络：真实接口是 2026-12-29 在宿主机
 * 用真登录态验过的，样本放在交接包（`feed_p1.json` / `enter_ok.json`），这里按同样结构裁剪。
 */
class DouyinLiveSourceTest {

    private val src = DouyinLiveSource()

    private fun obj(json: String) = AppJson.parseToJsonElement(json).jsonObject

    @Test
    fun `feedUrl 指纹参数齐且不带 a_bogus`() {
        val url = src.feedUrl()
        for (p in listOf(
            "aid=6383", "app_name=douyin_web", "action=load_more", "custom_count=50",
            "browser_name=Chrome", "browser_version=134.0.0.0", "os_name=Linux",
            "channel=channel_pc_web", "enter_from=link_share",
        )) {
            assertTrue("feedUrl 少了 $p：$url", url.contains(p))
        }
        assertTrue("feedUrl 不该带 a_bogus", !url.contains("a_bogus"))
    }

    @Test
    fun `enterUrl 带 web_rid 与双流开关且不带 a_bogus`() {
        val url = src.enterUrl("637140269106")
        assertTrue(url, url.contains("web_rid=637140269106"))
        assertTrue(url, url.contains("is_need_double_stream=false"))
        assertTrue(url, url.contains("browser_platform=Linux+x86_64") || url.contains("browser_platform=Linux%20x86_64"))
        assertTrue(url, !url.contains("a_bogus"))
    }

    @Test
    fun `feed 一条映射到 LiveRoom`() {
        val item = obj(
            """
            {
              "type": 1,
              "web_rid": "637140269106",
              "live_status": 0,
              "data": {
                "id_str": "7724537335204793130",
                "status": 0,
                "title": "和珅家百亿大豪宅",
                "user_count": 3672,
                "cover": {"url_list": ["https://p3.douyinpic.com/cover.jpeg"]},
                "owner": {
                  "id_str": "93111009904",
                  "nickname": "北京导游斌子",
                  "avatar_thumb": {"url_list": ["https://p26.douyinpic.com/avatar.jpeg"]}
                },
                "room_view_stats": {"display_value": 3620, "display_long": "3620在线观众"}
              }
            }
            """.trimIndent(),
        )
        val room = src.parseFeedRoom(item)!!
        // 对外房间号是 web_rid，不是 data.id_str（后者进房会被拒）
        assertEquals("637140269106", room.id)
        assertEquals(93111009904L, room.uid)
        assertEquals("和珅家百亿大豪宅", room.title)
        assertEquals("北京导游斌子", room.anchor)
        assertEquals("https://p3.douyinpic.com/cover.jpeg", room.cover)
        assertEquals("https://p26.douyinpic.com/avatar.jpeg", room.avatar)
        assertEquals(3620L, room.online)
        assertEquals("soda", room.sourceId)
        // feed 的 live_status/status 在在播样本里也是 0，不能拿来判在播
        assertEquals("", room.liveStatus)
        assertEquals("", room.area)
    }

    @Test
    fun `feed 缺 web_rid 或标题封面都空返回 null`() {
        assertNull(src.parseFeedRoom(obj("""{"data":{"title":"t"}}""")))
        assertNull(
            src.parseFeedRoom(obj("""{"web_rid":"1","data":{"title":"","cover":{"url_list":[]}}}""")),
        )
    }

    @Test
    fun `enter 回包取 data_data_0 空数组回 null`() {
        val ok = obj("""{"status_code":0,"data":{"data":[{"status":2,"title":"t"}]}}""")
        val room = src.parseEnterRoom(ok)!!
        assertEquals(2, (room["status"] as JsonPrimitive).intOrNull)
        assertNull(src.parseEnterRoom(obj("""{"status_code":0,"data":{"data":[]}}""")))
        assertNull(src.parseEnterRoom(obj("""{"status_code":0}""")))
    }

    @Test
    fun `状态映射 2 在播 4 下播 其它留空`() {
        assertEquals(LiveRoom.STATUS_ON, src.statusOf(2))
        assertEquals(LiveRoom.STATUS_OFF, src.statusOf(4))
        assertEquals("", src.statusOf(0))
        assertEquals("", src.statusOf(null))
    }

    @Test
    fun `人气优先 display_value 再 user_count_str 兜底`() {
        assertEquals(
            3620L,
            src.onlineOf(obj("""{"room_view_stats":{"display_value":3620},"user_count_str":"3000+"}""")),
        )
        assertEquals(3000L, src.onlineOf(obj("""{"user_count_str":"3000+"}""")))
        assertEquals(70000L, src.onlineOf(obj("""{"user_count_str":"7万+"}""")))
        assertEquals(
            1200L,
            src.onlineOf(obj("""{"stats":{"user_count_str":"1200"}}""")),
        )
        assertEquals(0L, src.onlineOf(obj("""{}""")))
    }

    @Test
    fun `选档 命中就用自己的 不命中按原画优先回落 并把 http 换成 https`() {
        val map = mapOf(
            "FULL_HD1" to "http://pull-hls.douyincdn.com/a.m3u8",
            "HD1" to "http://pull-hls.douyincdn.com/b.m3u8",
            "SD1" to "http://pull-hls.douyincdn.com/c.m3u8",
            "SD2" to "http://pull-hls.douyincdn.com/d.m3u8",
        )
        assertEquals("HD1", src.pickQuality(map, "HD1")!!.key)
        assertEquals("高清", src.pickQuality(map, "HD1")!!.label)
        assertEquals("FULL_HD1", src.pickQuality(map, "NOPE")!!.key)
        assertTrue(src.pickQuality(map, "HD1")!!.url.startsWith("https://pull-hls.douyincdn.com/b.m3u8"))
        // 只给低档时不会凑一个不存在的高档
        val low = mapOf("SD2" to "https://x/l.m3u8")
        assertEquals("SD2", src.pickQuality(low, "FULL_HD1")!!.key)
        assertEquals(null, src.pickQuality(emptyMap(), ""))
    }

    @Test
    fun `hlsMap 只收非空地址`() {
        val room = obj(
            """
            {"stream_url":{"hls_pull_url_map":{
              "FULL_HD1":"https://a/1.m3u8","HD1":"","SD1":"https://a/3.m3u8"
            }}}
            """.trimIndent(),
        )
        assertEquals(setOf("FULL_HD1", "SD1"), src.hlsMap(room).keys)
        assertEquals(0, src.hlsMap(obj("""{}""")).size)
    }

    @Test
    fun `flvMap 取同档位的 flv 线路`() {
        val room = obj(
            """
            {"stream_url":{
              "hls_pull_url_map":{"FULL_HD1":"https://a/1.m3u8","SD2":"https://a/4.m3u8"},
              "flv_pull_url":{"FULL_HD1":"http://b/1.flv","SD2":"http://b/4.flv","HD1":""}
            }}
            """.trimIndent(),
        )
        assertEquals(setOf("FULL_HD1", "SD2"), src.flvMap(room).keys)
        // hls 与 flv 各算各的，缺 flv 的档位不影响 hls
        assertEquals(setOf("FULL_HD1", "SD2"), src.hlsMap(room).keys)
        assertEquals(0, src.flvMap(obj("""{"stream_url":{}}""")).size)
    }

    @Test
    fun `开播时间秒与毫秒都归一成毫秒`() {
        assertEquals(1_700_000_000_000L, src.startedAtOf(obj("""{"create_time":1700000000}""")))
        assertEquals(1_700_000_000_000L, src.startedAtOf(obj("""{"create_time":1700000000000}""")))
        assertEquals(0L, src.startedAtOf(obj("""{"create_time":0}""")))
        assertEquals(0L, src.startedAtOf(obj("""{}""")))
    }

    @Test
    fun `numberIn 处理带加号与万`() {        assertEquals(3000L, src.numberIn("3000+"))
        assertEquals(70000L, src.numberIn("7万+"))
        assertEquals(0L, src.numberIn(null))
        assertEquals(0L, src.numberIn("很多"))
    }

    @Test
    fun `分区翻页 URL 带指纹 变体参数 与 offset`() {
        val v = src.partitionVariants("4_103")
        assertTrue("变体应该有多种写法", v.size >= 4)
        // 第一个变体：`partition=4_103` + `partition_type=4`
        assertEquals(listOf("partition" to "4_103", "partition_type" to "4"), v[0])
        // 裸 id 的变体也要有（web 端老写法就是纯数字）
        assertTrue(v.any { it.contains("partition" to "103") })
        val url = src.partitionApi("4_103", 2, 15, v[0])
        assertTrue(url, url.startsWith("https://live.douyin.com/webcast/web/partition/detail/room/?"))
        for (p in listOf("aid=6383", "app_name=douyin_web", "partition=4_103", "partition_type=4", "count=15", "offset=30")) {
            assertTrue("分区翻页 URL 少了 $p：$url", url.contains(p))
        }
    }

    @Test
    fun `分区翻页回包摊成 LiveRoom 空 id 丢掉 状态留空`() {
        val json = """
            [
              {"id":"637140269106","uid":"93111009904","title":"分区房","anchor":"斌子",
               "avatar":"https://a/av.jpeg","cover":"https://a/c.jpeg","online":321},
              {"id":"","title":"没有房间号","anchor":"x"},
              {"id":"888","title":"","anchor":"y"}
            ]
        """.trimIndent()
        val rooms = src.parseApiRooms(json)
        // 中间那条没有 web_rid，丢掉；没有标题的照样收（封面可能也有）
        assertEquals(listOf("637140269106", "888"), rooms.map { it.id })
        val first = rooms[0]
        assertEquals(93111009904L, first.uid)
        assertEquals("分区房", first.title)
        assertEquals("斌子", first.anchor)
        assertEquals("https://a/c.jpeg", first.cover)
        assertEquals("https://a/av.jpeg", first.avatar)
        assertEquals(321L, first.online)
        assertEquals("", first.liveStatus)
        assertEquals("", first.area)
        assertEquals(src.id, first.sourceId)
    }

    @Test
    fun `分区翻页回包是 RAW 或空数组都回空 不抛`() {
        assertTrue(src.parseApiRooms("RAW:<html>verify_check</html>").isEmpty())
        assertTrue(src.parseApiRooms("[]").isEmpty())
        assertTrue(src.parseApiRooms("").isEmpty())
    }

    @Test
    fun `feed 时间窗去重：见过的房不再推回 过期后重新可推`() {
        // 2026-12-29 实测：连着三批 feed 的 web_rid 交集 0、并集 60，所以翻页靠「每次要一批新的」；
        // 源层做第二道去重（第一道在 LiveController.loadMore，按 sourceId:id）。
        src.clearSeen()
        fun room(id: String) = com.yanchi.music.data.model.LiveRoom(
            id = id, uid = 0, title = "t$id", anchor = "a", cover = "", avatar = "",
            online = 0, area = "", sourceId = src.id, liveStatus = "",
        )
        val now = 1_000_000L
        val first = listOf(room("1"), room("2"), room("3"))
        assertEquals(listOf("1", "2", "3"), src.freshOf(first, now).map { it.id })
        src.noteSeen(first, now)
        // 同一批再来：全被窗口滤掉
        assertTrue(src.freshOf(first, now + 1_000L).isEmpty())
        // 夹一条新的：只剩新的
        assertEquals(listOf("4"), src.freshOf(first + room("4"), now + 2_000L).map { it.id })
        // 11 分钟后过期，1 又能推回来
        assertEquals(listOf("1"), src.freshOf(listOf(room("1")), now + 11 * 60_000L).map { it.id })
        src.clearSeen()
    }

    @Test
    fun `没注册也不会崩 源 id 与抖音视频源同用 soda`() {
        assertEquals(DouyinSource.ID, src.id)
        assertEquals("抖音直播", src.liveName)
        assertEquals("https://live.douyin.com/123", src.webUrl("123"))
        assertTrue(src.nativePlay)
        // 弹幕已经接了（WSS），但发弹幕仍然不做：没有登录态 + 现签，按钮不画
        assertNotNull("弹幕应该给出 Flow", src.danmakuFlow("123"))
        assertEquals(false, src.danmakuSendable)
        assertNotNull(src)
    }
}
