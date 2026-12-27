package com.yanchi.music.data.live

import com.yanchi.music.data.model.LiveArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨源分区的两个纯逻辑点（不碰网络、不碰 SourceRegistry）：
 *
 * 1. [LiveHub.splitAreaKey]：二级分区出口值 `"源id:站内分区id"` 的拆分。
 *    跨源合并后各站分区 id 会撞号（B 站一级 1/2/3，虎牙 gid 也是 1/2/3），
 *    界面拿到的值必须能反查回「哪一家的哪个分区」，拆错了就会去错站查。
 *
 * 2. [LiveArea.groupKey]：归并组名的兜底（源没声明 group 时用自己的名字）。
 */
class LiveAreaKeyTest {

    @Test
    fun `带源前缀时拆成源和不带前缀的分区`() {
        val (sid, cid) = LiveHub.splitAreaKey("huya:1")
        assertEquals("huya", sid)
        assertEquals("1", cid)
    }

    @Test
    fun `分区 id 里再出现冒号时只按第一个冒号拆`() {
        val (sid, cid) = LiveHub.splitAreaKey("bilibili:2:extra")
        assertEquals("bilibili", sid)
        assertEquals("2:extra", cid)
    }

    @Test
    fun `没有前缀时源为空、原值原样当分区 id`() {
        val (sid, cid) = LiveHub.splitAreaKey("2")
        assertEquals("", sid)
        assertEquals("2", cid)
    }

    @Test
    fun `空值不抛异常`() {
        val (sid, cid) = LiveHub.splitAreaKey("")
        assertEquals("", sid)
        assertEquals("", cid)
    }

    @Test
    fun `冒号在开头不算前缀`() {
        val (sid, cid) = LiveHub.splitAreaKey(":1")
        assertEquals("", sid)
        assertEquals(":1", cid)
    }

    @Test
    fun `groupKey 没声明时用自己的名字`() {
        val a = LiveArea(id = "1", name = "娱乐")
        assertEquals("娱乐", a.groupKey)
        assertFalse(a.isChild)
    }

    @Test
    fun `groupKey 声明了归并组就用组名`() {
        val a = LiveArea(id = "g_ol", name = "网游竞技", sourceId = "huya", group = "网游")
        assertEquals("网游", a.groupKey)
        assertFalse(a.isChild)
    }

    @Test
    fun `二级分区 isChild 为真且 parentId 是组名`() {
        val c = LiveArea(
            id = "huya:1", name = "英雄联盟", parentId = "网游", parentName = "网游",
            sourceId = "huya", group = "网游",
        )
        assertTrue(c.isChild)
        assertEquals("网游", c.parentId)
        assertEquals("网游", c.groupKey)
    }
}
