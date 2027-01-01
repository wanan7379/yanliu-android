package com.yanchi.music.data.source.decl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 虎牙直播那份**配置**的离线判据（2027-01-01 复测的响应形状，值照抄）。
 *
 * 直播配置是新加的一层，最容易错的地方不是请求而是「字段路径对不对」——
 * 虎牙的 `roomName` 大面积是空串、分区页的一级名字压根不在页面上。
 * 这些都不需要联网就能钉住，所以钉在这里：站点改结构时先红这一条。
 */
class HuyaLiveConfigTest {

    private fun config(): LiveConfig {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/assets/sources/live/huya.json")
            if (f.exists()) return LiveConfigParser.parse(f.readText())
            dir = dir.parentFile
        }
        error("找不到 live/huya.json")
    }

    @Test
    fun 四段取数都在且分区页写全了名字() {
        val cfg = config()
        assertEquals("huya", cfg.id)
        assertEquals("虎牙直播", cfg.liveName)
        assertTrue("直播列表只回在播房，所以能搜", cfg.searchable)
        assertTrue("要画分区 chip", cfg.hasAreas)
        assertEquals("虎牙没探到排序参数，不硬造顺序", 0, cfg.areaSorts.size)
        assertEquals("https://www.huya.com/" + "${'$'}{roomId}", cfg.webUrl)

        assertTrue("推荐流", cfg.recommend != null)
        assertTrue("搜索", cfg.search != null)
        assertTrue("分区房间", cfg.areaRooms != null)
        // 一级名字页面上读不到（四个 <title> 全一样），只能由配置写死
        assertEquals(listOf("g_ol", "g_sy", "g_pc", "g_yl"), cfg.areas.map { it.id })
        assertEquals(listOf("网游竞技", "手游休闲", "单机热游", "娱乐天地"), cfg.areas.map { it.name })
        assertEquals(listOf("网游", "手游", "单机游戏", "娱乐"), cfg.areas.map { it.group })
        assertTrue("分区页靠 dom 选卡片", cfg.areas.all { it.query.domItems == "li.g-gameCard-item" })
    }

    /** 真实 `data.datas[0]`：`roomName` 是空串，标题只能落到 `introduction` */
    private val recBody = """
        {"status":200,"data":{"totalPage":68,"datas":[
          {"profileRoom":"998","uid":"294636272","roomName":"","introduction":"新主播，双5090~顶尖画质~",
           "gameFullName":"主机游戏","nick":"狂鸟丶楚河-90327",
           "avatar180":"https://huyaimg.msstatic.com/avatar/1086/bf/fd.png",
           "screenshot":"https://live-cover.msstatic.com/huyalive/294636272-1.jpg","totalCount":"5949807"}
        ]}}
    """.trimIndent()

    @Test
    fun 推荐行映射成直播间且标题能回落到简介() {
        val q = config().recommend!!
        val row = DeclText.rowsIn(recBody, q.query, "huya").single()
        fun f(k: String) = DeclText.fieldOf(row, q.query, k, "huya")
        println("推荐: id=${f("id")} title=${f("title")} anchor=${f("anchor")} online=${f("online")}")

        assertEquals("998", f("id"))
        assertEquals("roomName 空串时要落到 introduction", "新主播，双5090~顶尖画质~", f("title"))
        assertEquals("主机游戏", f("area"))
        assertEquals("5949807", f("online"))
        assertEquals("列表只回在播房，状态写死 ON", "ON", f("liveStatus"))
        assertEquals("狂鸟丶楚河-90327", f("anchor"))
    }

    /** 真实 `response.3.docs` 一条（搜索只收 `3` = 直播间） */
    private val searchBody = """
        {"response":{"3":{"docs":[
          {"room_id":333003,"uid":2367547387,"game_roomName":"","game_introduction":"新年快乐！9点训练",
           "game_nick":"Zz1tai姿态","game_imgUrl":"https://huyaimg.msstatic.com/avatar/1076/84/3e.png",
           "game_total_count":3663274,"gameName":"英雄联盟"}
        ]}}}
    """.trimIndent()

    @Test
    fun 搜索走_response点3_docs_分组() {
        val q = config().search!!
        val rows = DeclText.rowsIn(searchBody, q.query, "huya")
        assertEquals("分组路径是 response.3.docs", 1, rows.size)
        val row = rows.single()
        assertEquals("333003", DeclText.fieldOf(row, q.query, "id", "huya"))
        assertEquals("英雄联盟", DeclText.fieldOf(row, q.query, "area", "huya"))
        assertEquals(
            "新年快乐！9点训练",
            DeclText.fieldOf(row, q.query, "title", "huya"),
        )
    }

    @Test
    fun 一级分区没选二级就不发分区请求() {
        val q = config().areaRooms!!
        assertEquals(listOf("areaId"), q.requireParams)
        assertEquals("${'$'}{areaId}", q.query.params["gameId"])
        assertEquals("${'$'}{page1}", q.query.params["page"])
    }

    /** 页面上的二级分区卡：`data-gid` 与 `gameId` 同值 */
    private val areaHtml = """
        <ul><li class="g-gameCard-item" data-gid="1" title="英雄联盟"><img src="a.png"></li>
        <li class="g-gameCard-item" data-gid="862" title="CS2"><img src="b.png"></li></ul>
    """.trimIndent()

    @Test
    fun 分区页用_dom_取卡片() {
        val page = config().areas.first()
        val rows = DeclText.rowsIn(areaHtml, page.query, "huya")
        val pairs = rows.map {
            DeclText.fieldOf(it, page.query, "id", "huya") to
                DeclText.fieldOf(it, page.query, "title", "huya")
        }
        println("分区卡: $pairs")
        assertEquals(listOf("1" to "英雄联盟", "862" to "CS2"), pairs)
    }
}
