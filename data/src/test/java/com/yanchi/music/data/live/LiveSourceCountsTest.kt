package com.yanchi.music.data.live

import com.yanchi.music.data.model.LiveRoom
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveSourceCountsTest {
    private fun room(id: String, src: String) = LiveRoom(id = id, sourceId = src)

    @Test
    fun `按源统计条数_按回答顺序排_其余补后`() {
        val rooms = listOf(
            room("1", "bilibili"), room("2", "huya"), room("3", "bilibili"),
            room("4", "douyu"), room("5", "huya"),
        )
        assertEquals(
            listOf("huya" to 2, "bilibili" to 2, "douyu" to 1),
            LiveHub.sourceCounts(rooms, listOf("huya", "bilibili")),
        )
    }

    @Test
    fun `回答里没有的源补后面_空回答按出现顺序_空列表回空`() {
        val rooms = listOf(room("1", "douyu"), room("2", "bilibili"))
        assertEquals(
            listOf("bilibili" to 1, "douyu" to 1),
            LiveHub.sourceCounts(rooms, listOf("bilibili", "missing")),
        )
        assertEquals(
            listOf("douyu" to 1, "bilibili" to 1),
            LiveHub.sourceCounts(rooms),
        )
        assertEquals(emptyList<Pair<String, Int>>(), LiveHub.sourceCounts(emptyList(), listOf("bilibili")))
    }
}
