package com.yanchi.music.ui.video

import android.content.SharedPreferences
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.ui.UiState
import com.yanchi.music.ui.testing.FakePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视频域里两处**纯记账**的口径：列表去重、播放进度落盘。
 *
 * 为什么单拎这两条：它们不碰播放器、不碰网络，是 [VideoController] 里少数
 * 「判错了只会在真机上表现为列表重复 / 进度丢了」的分支；用假 prefs 就能钉死，
 * 不必等设备。取流、失败切换那些要走播放器与源接口的路径不在这里。
 */
class VideoControllerTest {

    private fun controller(prefs: SharedPreferences = FakePrefs()) = VideoController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        read = { UiState() },
        write = {},
        pausePlayer = {},
        videoOf = { null },
        prefs = prefs,
        // 这两条用例都不该走到 Context；真走到了说明范围跑偏了，直接炸出来
        ctx = { error("这些用例不该碰 Context") },
    )

    private fun mv(id: String, title: String, author: String) = MvItem(
        id = id, title = title, author = author, coverUrl = null, durationMs = 1_000L,
    )

    @Test
    fun `同一条视频重复出现只留一条，顺序不变`() {
        val list = listOf(
            mv("1", "甲", "A"),
            mv("2", "乙", "B"),
            mv("1", "甲", "A"),
        )

        assertEquals(listOf("1", "2"), controller().dedupVideo(list).map { it.id })
    }

    @Test
    fun `不同 id 但标题与作者相同也算重复（大小写与首尾空格不敏感）`() {
        val list = listOf(
            mv("1", "  同一支 ", "UP"),
            mv("2", "同一支", "up"),
            mv("3", "另一支", "UP"),
        )

        assertEquals(listOf("1", "3"), controller().dedupVideo(list).map { it.id })
    }

    @Test
    fun `进度变化超过两秒才落盘，读回来的就是落盘那份`() {
        val prefs = FakePrefs()
        val c = controller(prefs)

        c.saveVideoPos("bv1", 2_500L)

        assertEquals(2_500L, prefs.longs["bv1"])
        assertEquals(2_500L, c.videoPosOf("bv1"))
    }

    @Test
    fun `进度没到正数就不记，读回默认值`() {
        val prefs = FakePrefs()
        val c = controller(prefs)

        c.saveVideoPos("bv2", 0L)

        assertTrue(prefs.longs.isEmpty())
        assertEquals(0L, c.videoPosOf("bv2"))
    }
}
