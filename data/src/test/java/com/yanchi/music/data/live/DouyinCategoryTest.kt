package com.yanchi.music.data.live

import com.yanchi.music.data.source.douyin.DouyinCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抖音分区页解析。样本取自 2026-12-30 宿主机抓的 `live.douyin.com/categorynew/4_103`
 * （1,662,951 B），这里只留结构相同的两小段，转义形态（`\"` / `\u0026`）原样保留 ——
 * 解析器最容易错的就是这两处，样本失真就测不出来了。
 */
class DouyinCategoryTest {

    /** raw string：`\"` 与 `\u0026` 都必须**原样**留在字符串里，不能先被 Kotlin 解成 `"` 和 `&` */
    private val sample = """
        self.__pace_f.push([1,"f:[\"${'$'}\",\"${'$'}L14\",null,{\"categoryLevel\":1,\"categoryData\":[{\"partition\":{\"id_str\":\"101\",\"type\":4,\"title\":\"聊天\"},\"sub_partition\":[]},{\"partition\":{\"id_str\":\"103\",\"type\":4,\"title\":\"游戏\"},\"sub_partition\":[{\"partition\":{\"id_str\":\"1011032\",\"type\":1,\"title\":\"三角洲行动\"},\"sub_partition\":[]}]}],\"tdkMeta\":{\"title\":\"\"},\"partitionData\":{},\"roomsData\":{\"count\":1,\"offset\":1,\"data\":[{\"room\":{\"id_str\":\"7724779348875938586\",\"title\":\"高敏赋能狙神统治顶分局\",\"cover\":{\"url_list\":[\"https://p11-webcast-sign.douyinpic.com/image-cut-tos-priv/370c.image?lk3s=7945d550\u0026x-expires=1801171677\u0026x-signature=abc\"]}},\"live_room_mode\":1,\"like_count\":0,\"room_view_stats\":{\"is_hidden\":false,\"display_short\":\"7307\",\"display_value\":7307},\"owner\":{\"nickname\":\"亦凡faraway\",\"id_str\":\"2491940019637299\"},\"web_rid\":\"190383553109\"}]}"])
    """.trimIndent()

    @Test
    fun `分区树只认type4的一级_二级type1不混进来`() {
        val tops = DouyinCategory.tops(sample)
        assertEquals(listOf("4_101", "4_103"), tops.map { it.id })
        assertEquals(listOf("聊天", "游戏"), tops.map { it.name })
        assertTrue("二级（三角洲行动）不该出现在一级里", tops.none { it.name == "三角洲行动" })
    }

    @Test
    fun `房间块取web_rid_主播_人气_标题`() {
        val rooms = DouyinCategory.rooms(sample, "douyin")
        assertEquals(1, rooms.size)
        val r = rooms.first()
        assertEquals("190383553109", r.id)
        assertEquals("亦凡faraway", r.anchor)
        assertEquals("高敏赋能狙神统治顶分局", r.title)
        assertEquals(7307L, r.online)
        assertEquals(2491940019637299L, r.uid)
        assertEquals("douyin", r.sourceId)
    }

    @Test
    fun `封面里的u0026要还原成and_否则URL带不动`() {
        val cover = DouyinCategory.rooms(sample, "douyin").first().cover
        assertNotNull(cover)
        assertTrue("封面 URL 不能留着字面 \\u0026：$cover", !cover.contains("\\u0026"))
        assertTrue("封面 URL 必须带正常 query 分隔符：$cover", cover.contains("&x-expires="))
    }

    @Test
    fun `页面改版或壳页时回空_不抛也不编`() {
        assertEquals(0, DouyinCategory.tops("<html><body>壳页</body></html>").size)
        assertEquals(0, DouyinCategory.rooms("<html><body>壳页</body></html>", "douyin").size)
    }

    @Test
    fun `一级id补上页面路径前缀`() {
        assertEquals("4_103", DouyinCategory.pathOf("103"))
        assertEquals("4_103", DouyinCategory.pathOf("4_103"))
        assertEquals("https://live.douyin.com/categorynew/4_103", DouyinCategory.pageUrl("103"))
    }
}
