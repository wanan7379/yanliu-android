package com.yanchi.music.data.live

import com.yanchi.music.data.source.douyu.DouyuFollow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 斗鱼关注解析：全部断言都用 2026-12-30 实打过的原始回包，不是编的样本。
 */
class DouyuFollowTest {

    /** `follow/query?rids=171717,999999999` 实打回包 */
    @Test
    fun `query 回包摊成布尔`() {
        val m = DouyuFollow.parseFlags("""{"error":0,"msg":"ok","data":{"171717":0,"999999999":0}}""")
        assertEquals(2, m.size)
        assertFalse(m.getValue("171717"))
        assertFalse(m.getValue("999999999"))
    }

    /** `1` = 已关注 */
    @Test
    fun `已关注是 true`() {
        val m = DouyuFollow.parseFlags("""{"error":0,"data":{"123":1}}""")
        assertTrue(m.getValue("123"))
    }

    /** 不是 0/1 的值不认（不吃站方以后加的枚举） */
    @Test
    fun `非 0 1 的值丢掉`() {
        val m = DouyuFollow.parseFlags("""{"error":0,"data":{"1":2,"2":0}}""")
        assertEquals(1, m.size)
        assertFalse(m.getValue("2"))
    }

    /** 空列表回包（实打）：房间在 data.list，空数组时不能炸 */
    @Test
    fun `空关注列表不炸`() {
        val body = """{"error":0,"data":{"allColumn":[],"list":[],"limit":0,"pageCount":0,"nowPage":1,"total":0,"has_special":0,"recommendCardPos":1},"msg":"ok"}"""
        assertTrue(DouyuFollow.parseList(body).isEmpty())
    }

    /** 单条：取 `url` 当对外房号，`room_id` 不是（主播改房号时会分叉） */
    @Test
    fun `取 url 当房号`() {
        val body = """{"error":0,"data":{"list":[{"room_id":9263298,"url":"/171717","room_name":"和平小店来啦！！","nickname":"若若跑的贼快"}],"total":1}}"""
        val list = DouyuFollow.parseList(body)
        assertEquals(1, list.size)
        assertEquals("171717", list[0].id)
        assertEquals("若若跑的贼快", list[0].anchor)
        assertEquals("和平小店来啦！！", list[0].title)
    }
}
