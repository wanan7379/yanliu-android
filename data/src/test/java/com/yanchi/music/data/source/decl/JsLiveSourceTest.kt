package com.yanchi.music.data.source.decl

import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSecond
import com.yanchi.music.data.model.LiveSort
import com.yanchi.music.data.source.LiveSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脚本直播源的**契约**判据（不跑 WebView：runner 打桩）。
 *
 * 钉三件事：脚本吐的行怎么变 [LiveRoom]、脚本没写/报错时怎么退回手写源、
 * 参数有没有原样送到脚本（`sort` 丢了界面切「最新」就不生效）。
 */
class JsLiveSourceTest {

    /** 打桩 runner：按函数名回一段 JSON，顺带记下送进去的参数 */
    private class Stub(private val answers: Map<String, String?>) : (String, JsonObject) -> String? {
        val seen = LinkedHashMap<String, JsonObject>()
        override fun invoke(fn: String, arg: JsonObject): String? {
            seen[fn] = arg
            return answers[fn]
        }
    }

    private fun base() = object : LiveSource {
        override val id = "douyu"
        override val liveName = "斗鱼直播"
        override val searchable = true
        override val hasAreas = true
        override val areaSorts = listOf(LiveSort.LATEST)

        override suspend fun recommend(page: Int, size: Int) =
            listOf(LiveRoom(id = "手写推荐", sourceId = "douyu"))

        override suspend fun search(keyword: String, page: Int, size: Int) =
            listOf(LiveRoom(id = "手写搜索", sourceId = "douyu"))

        override suspend fun areas() = listOf(LiveArea(id = "1", name = "网游", sourceId = "douyu"))

        override suspend fun areaRooms(
            parentId: String,
            areaId: String,
            page: Int,
            size: Int,
            sort: String,
        ) = listOf(LiveRoom(id = "手写分区", sourceId = "douyu"))
    }

    private val recJson = """
        [{"id":"9999","uid":123,"title":"标题","anchor":"主播","avatar":"https://a/1.png",
          "cover":"https://c/1.jpg","online":4264000,"area":"英雄联盟","liveStatus":"ON"}]
    """.trimIndent()

    private fun source(
        answers: Map<String, String?>,
        secondKind: LiveSecond = LiveSecond.NONE,
    ): Pair<JsLiveSource, Stub> {
        val stub = Stub(answers)
        val src = JsLiveSource(
            id = "douyu",
            liveName = "斗鱼直播（脚本）",
            pageUrl = "https://www.douyu.com/",
            script = "var VG={}",
            searchable = true,
            hasAreas = true,
            areaSorts = listOf(LiveSort.HOT, LiveSort.LATEST),
            secondKind = secondKind,
            base = base(),
            runner = stub,
        )
        return src to stub
    }

    @Test
    fun 脚本房间映射成直播间且带源标记() = runBlocking {
        val (src, _) = source(mapOf("liveRecommend" to recJson), secondKind = LiveSecond.WATCHED)
        val room = src.recommend(0, 20).single()
        assertEquals("9999", room.id)
        assertEquals("标题", room.title)
        assertEquals("主播", room.anchor)
        assertEquals(4264000L, room.online)
        assertEquals("英雄联盟", room.area)
        assertEquals(LiveRoom.STATUS_ON, room.liveStatus)
        assertEquals("脚本房间的来源要写成本源 id", "douyu", room.sourceId)
        assertEquals(LiveSecond.WATCHED, room.secondKind)
    }

    @Test
    fun 脚本没写这一层就转给手写源() = runBlocking {
        val (src, _) = source(mapOf("liveRecommend" to null))
        assertEquals("手写推荐", src.recommend(0, 20).single().id)
        assertEquals("手写搜索", src.search("斗鱼", 0, 20).single().id)
        assertEquals("1", src.areas().single().id)
        assertEquals("手写分区", src.areaRooms("1").single().id)
    }

    @Test
    fun 脚本报错也转给手写源() = runBlocking {
        val (src, _) = source(mapOf("liveSearch" to """{"__error":"接口 403"}"""))
        assertEquals("手写搜索", src.search("斗鱼", 0, 20).single().id)
    }

    @Test
    fun 分区两级的父子关系原样保留() = runBlocking {
        val areasJson = """
            [{"id":"2","name":"网游竞技","group":"网游"},
             {"id":"183","name":"英雄联盟","parentId":"2"}]
        """.trimIndent()
        val (src, _) = source(mapOf("liveAreas" to areasJson))
        val list = src.areas()
        assertEquals(2, list.size)
        assertEquals("", list[0].parentId)
        assertEquals("网游", list[0].group)
        assertEquals("2", list[1].parentId)
        assertEquals("douyu", list[1].sourceId)
    }

    @Test
    fun 分区房间的参数原样送给脚本() = runBlocking {
        val (src, stub) = source(mapOf("liveAreaRooms" to recJson))
        src.areaRooms(parentId = "2", areaId = "183", page = 1, size = 30, sort = LiveSort.LATEST)
        val arg = stub.seen["liveAreaRooms"]
        assertNotNull("脚本该被调到", arg)
        assertEquals("2", arg!!["parentId"]?.jsonPrimitive?.content)
        assertEquals("183", arg["areaId"]?.jsonPrimitive?.content)
        assertEquals("1", arg["page"]?.jsonPrimitive?.content)
        assertEquals("30", arg["size"]?.jsonPrimitive?.content)
        assertEquals("最新开播这个键不能丢，丢了界面切排序就没效", LiveSort.LATEST, arg["sort"]?.jsonPrimitive?.content)
    }

    @Test
    fun 取流与弹幕仍归手写源() = runBlocking {
        val (src, _) = source(emptyMap())
        assertTrue("脚本只写列表，取流要留给手写那份", src.play("9999") == null)
        assertTrue("没有手写源给弹幕就没有弹幕层", src.danmakuFlow("9999") == null)
        assertTrue(src.followed().isEmpty())
    }
}
