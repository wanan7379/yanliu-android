package com.yanchi.music.data.live

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音房判定。两个数字都来自实测，不是拍的：
 * - B 站语音点唱厅 `1712257674` 的 ts，视频轨 100×178；
 * - 同区「全麦颜值歌手」`27632810` 的 ts，视频轨 540×960。
 */
class LiveModesTest {

    @Test
    fun `语音房的占位画面判成只有声音`() {
        assertTrue(LiveModes.voiceOnly(hasVideoTrack = true, videoWidth = 100))
    }

    @Test
    fun `真竖屏房不被误判`() {
        assertFalse(LiveModes.voiceOnly(hasVideoTrack = true, videoWidth = 540))
    }

    @Test
    fun `普通视频房不被误判`() {
        assertFalse(LiveModes.voiceOnly(hasVideoTrack = true, videoWidth = 1280))
        assertFalse(LiveModes.voiceOnly(hasVideoTrack = true, videoWidth = 1920))
    }

    @Test
    fun `没有视频轨的流就是只有声音`() {
        assertTrue(LiveModes.voiceOnly(hasVideoTrack = false, videoWidth = 0))
    }

    @Test
    fun `有视频轨但宽度还没到时不判_避免真视频房闪封面`() {
        assertFalse(LiveModes.voiceOnly(hasVideoTrack = true, videoWidth = 0))
    }

    @Test
    fun `阈值边界`() {
        assertTrue(LiveModes.voiceOnly(true, 240))
        assertFalse(LiveModes.voiceOnly(true, 241))
    }
}
