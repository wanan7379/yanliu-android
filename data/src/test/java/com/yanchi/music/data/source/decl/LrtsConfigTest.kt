package com.yanchi.music.data.source.decl

import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 懒人听书那份**配置**的离线判据。
 *
 * 背景：这个源原来手写在 `source/lrts`，取流靠开隐藏 WebView 点第 N 集、劫 `tencentmusic` 的 m4a
 * （web 端没给取流接口）。2027-01 用真登录态复测发现 `ajax/getListenPath` 就回现签直链
 * （`data.path`，ttl 24h），于是整条链都能用配置表达，不需要 WebView 了。
 *
 * 这里不联网：输入是**真实抓下来的响应片段**，断言的是「字段规则有没有对准那几个键」，
 * 站点哪天改结构，先红的是这个用例，而不是用户点了播放没反应。
 */
class LrtsConfigTest {

    private fun config(): SourceConfig {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/assets/sources/lrts.json")
            if (f.exists()) return SourceConfigParser.parse(f.readText())
            dir = dir.parentFile
        }
        error("找不到 lrts.json")
    }

    /** 真实搜索响应里 bookResult / albumResult / readResult 各取一条（字段已裁剪，值保持原样） */
    private val searchBody = """
        {"apiStatus":0,"data":{
          "bookResult":{"count":87,"list":[
            {"id":50678018,"name":"三体|精品广播剧（全六季）|刘慈欣","announcer":"729声工场，喜马拉雅",
             "cover":"https://bookpic.lrts.me/Z9YQw2ze84it32ATiuRJRxvodQo58MUb-1-50678018.png","sections":97,"payType":2}
          ]},
          "albumResult":{"count":9,"list":[
            {"id":671244,"name":"三体 文明纪元","nickName":"黑森林童话",
             "cover":"https://bookpic.lrts.me/niehpy71scfj4k0uctshdaawXjhmzlng.png","sections":13}
          ]},
          "readResult":{"count":8,"list":[
            {"id":95978,"name":"随身带个传送门","author":"三体折叠",
             "cover":"https://bookpic.lrts.me/YWTX_10556581803394603-YUbFiULGTcMYMgIK.jpg"}
          ]}
        }}
    """.trimIndent()

    @Test
    fun 配置装载后仍然是有声书源() {
        val cfg = config()
        assertEquals("lrts", cfg.id)
        assertTrue("听书站只出有声书", MediaKind.AUDIOBOOK in cfg.kinds)
        assertTrue("要登录才有搜索结果（未登录回 485）", cfg.login)
        assertEquals("data.path", cfg.stream?.urlPath)
    }

    @Test
    fun 搜索三类条目都映射成书() {
        val s = config().search
        val songs = DeclText.rowsIn(searchBody, s, "lrts").mapNotNull { DeclText.mapSong(it, s, "lrts") }
        println("搜索映射: " + songs.joinToString { "${it.id}/${it.title}/${it.artist}" })

        assertEquals("bookResult/albumResult/readResult 三组都要收", 3, songs.size)
        assertEquals("50678018", songs[0].id)
        assertEquals("三体|精品广播剧（全六季）|刘慈欣", songs[0].title)
        assertEquals("artist 依次认 announcer/nickName/author", "729声工场，喜马拉雅", songs[0].artist)
        assertEquals("没有 announcer 时退到 nickName", "黑森林童话", songs[1].artist)
        assertEquals("没有 announcer/nickName 时退到 author", "三体折叠", songs[2].artist)
        // 搜索一条 = 一本书，界面靠这个字面量决定「点进去看目录」而不是「直接取流」
        assertTrue("每条都必须是 extra=book", songs.all { it.extra == "book" })
    }

    /** 真实 getBookMenu 里的一集（字段值照抄） */
    private val menuBody = """
        {"apiStatus":0,"sections":97,"list":[
          {"id":5067801800010001,"sectionId":"5067801800010001","section":1,"state":1,
           "name":"《三体》广播剧最终季主题曲 《歌者》- 谭维维","length":248,"size":"1513835",
           "payType":0,"feeType":0,"listenPrice":"0","tmeId":"1230805928"}
        ]}
    """.trimIndent()

    @Test
    fun 目录里的每一集自带取流要的三个参数() {
        val d = config().albums.getValue("AUDIOBOOK").detail!!
        // getBookDetail 那份响应里 meta 取到的值会以 `${info.xxx}` 暴露给曲目行
        val ctx = mapOf(
            "albumId" to "50678018",
            "id" to "50678018",
            "page" to "0",
            "page1" to "1",
            "size" to "200",
            "info.name" to "三体|精品广播剧（全六季）|刘慈欣",
            "info.artist" to "729声工场，喜马拉雅",
            "info.cover" to "https://bookpic.lrts.me/Z9YQw2ze84it32ATiuRJRxvodQo58MUb-1-50678018.png",
        )
        val song = DeclText.rowsIn(menuBody, d.songs, "lrts")
            .mapNotNull { DeclText.mapSong(it, d.songs, "lrts", ctx) }
            .single()
        println("曲目: id=${song.id} title=${song.title} extra=${song.extra} dur=${song.durationMs}")

        assertEquals("id 取的是 sectionId（取流要用它当 resId）", "5067801800010001", song.id)
        assertEquals("248 秒要换成毫秒", 248_000L, song.durationMs)
        assertEquals("书名/主播/封面从 info 那份响应引进来", "三体|精品广播剧（全六季）|刘慈欣", song.album)
        assertEquals("729声工场，喜马拉雅", song.artist)
        // 取流只认这三个键：书 id、集 id、集序号
        assertEquals(
            """{"book":"50678018","sid":"5067801800010001","sec":"1"}""",
            song.extra,
        )
    }

    /**
     * 取流请求的**最终 query**。
     *
     * 这串是 2027-01-01 用真登录态 curl 打通过的（回了 `data.path` = tencentmusic 的 m4a，ttl 86400000），
     * 所以这里钉住它：参数名或取值来源一改，这条用例就红，而不是等到机上播放失败。
     */
    @Test
    fun 取流请求的参数与实测一致() {
        val cfg = config()
        val stream = cfg.stream!!
        val song = Song(
            id = "5067801800010001",
            sourceId = "lrts",
            title = "《三体》广播剧最终季主题曲",
            artist = "729声工场",
            album = "三体|精品广播剧",
            coverUrl = "",
            durationMs = 248_000L,
            extra = """{"book":"50678018","sid":"5067801800010001","sec":"1"}""",
        )
        // 与 DeclVars.songVars 的约定一致：extra 里的 JSON 摊平成 `${extra.<键>}`
        val extra = kotlinx.serialization.json.Json
            .parseToJsonElement(song.extra)
            .let { it as kotlinx.serialization.json.JsonObject }
            .mapValues { (_, v) -> (v as kotlinx.serialization.json.JsonPrimitive).content }
            .mapKeys { (k, _) -> "extra.$k" }
        val ctx = extra + mapOf("songId" to song.id, "songIdBare" to song.id)

        val query = stream.params.entries.joinToString("&") { (k, v) ->
            "$k=" + DeclText.fill(v, ctx, "lrts")
        }
        println("取流 query: $query")
        assertEquals(
            "entityId=50678018&entityType=1&resId=5067801800010001&section=1&opType=0&quality=1",
            query,
        )
    }
}
