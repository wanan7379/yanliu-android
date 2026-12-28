package com.yanchi.music.data.live

import com.yanchi.music.data.model.LiveRoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 关注列表的纯规则：key 口径、开播边沿、本地与站点列表合并 */
class LiveFollowRulesTest {

    private fun room(id: String, source: String = "bilibili", title: String = "t$id", anchor: String = "a$id") =
        LiveRoom(id = id, title = title, anchor = anchor, sourceId = source)

    @Test
    fun `key 用源加房间号_不同源同房号不撞`() {
        val b = room("1", "bilibili")
        val d = room("1", "douyu")
        assertEquals("bilibili:1", LiveFollowRules.key(b))
        assertEquals("douyu:1", LiveFollowRules.key(d))
        assertTrue(LiveFollowRules.key(b) != LiveFollowRules.key(d))
    }

    @Test
    fun `只有上一轮明确 OFF 这一轮 ON 才提醒`() {
        val k = "bilibili:1"
        assertEquals(setOf(k), LiveFollowRules.started(mapOf(k to false), mapOf(k to true)))
    }

    @Test
    fun `没有基线时不提醒_避免关注在播主播立刻误报`() {
        val k = "bilibili:1"
        assertTrue(LiveFollowRules.started(emptyMap(), mapOf(k to true)).isEmpty())
    }

    @Test
    fun `持续在播_下播_未知都不提醒`() {
        val k = "bilibili:1"
        assertTrue(LiveFollowRules.started(mapOf(k to true), mapOf(k to true)).isEmpty())
        assertTrue(LiveFollowRules.started(mapOf(k to false), mapOf(k to false)).isEmpty())
        assertTrue(LiveFollowRules.started(mapOf(k to true), mapOf(k to false)).isEmpty())
        assertTrue(LiveFollowRules.started(mapOf("bilibili:2" to false), mapOf(k to true)).isEmpty())
    }

    @Test
    fun `多房间只挑出 OFF 到 ON 的那几个`() {
        val a = "bilibili:1"
        val b = "huya:2"
        val c = "douyu:3"
        val prev = mapOf(a to false, b to true, c to false)
        val cur = mapOf(a to true, b to true, c to false)
        assertEquals(setOf(a), LiveFollowRules.started(prev, cur))
    }

    @Test
    fun `合并时本地在前_远端非空字段刷新_本地独有保留`() {
        val local = listOf(
            room("1", title = "旧标题", anchor = "旧主播").copy(uid = 10L),
            room("2", title = "本地独有"),
        )
        val remote = listOf(
            room("1", title = "新标题", anchor = "").copy(uid = 99L, cover = "https://cover"),
            room("3", title = "远端独有"),
        )
        val merged = LiveFollowRules.merge(local, remote)
        assertEquals(listOf("1", "2", "3"), merged.map { it.id })
        val one = merged.first()
        assertEquals("新标题", one.title)
        assertEquals("旧主播", one.anchor)
        assertEquals(99L, one.uid)
        assertEquals("https://cover", one.cover)
        assertEquals("本地独有", merged[1].title)
    }

    @Test
    fun `远端重复 key 只追加一次`() {
        val remote = listOf(room("1", title = "A"), room("1", title = "B"))
        val merged = LiveFollowRules.merge(emptyList(), remote)
        assertEquals(1, merged.size)
        assertEquals("A", merged.first().title)
    }

    @Test
    fun `合并刷新 liveStatus 与 startedAt_远端非在播清掉开播时间`() {
        val local = listOf(
            room("1").copy(liveStatus = "OFF", startedAt = 0L),
            room("2").copy(liveStatus = "ON", startedAt = 111L),
            room("3").copy(liveStatus = "ON", startedAt = 222L),
        )
        val remote = listOf(
            room("1").copy(liveStatus = "ON", startedAt = 333L),
            room("2").copy(liveStatus = "OFF", startedAt = 0L),
            room("3").copy(liveStatus = "", startedAt = 0L),
        )
        val merged = LiveFollowRules.merge(local, remote)
        assertEquals("ON", merged[0].liveStatus)
        assertEquals(333L, merged[0].startedAt)
        assertEquals("OFF", merged[1].liveStatus)
        assertEquals(0L, merged[1].startedAt)
        assertEquals("ON", merged[2].liveStatus)
        assertEquals(222L, merged[2].startedAt)
    }
}
