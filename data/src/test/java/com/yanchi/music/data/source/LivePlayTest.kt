package com.yanchi.music.data.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LivePlay.playable] 的**离线**用例。
 *
 * 为什么值得单独测：这一条判据同时被两处用——直播间决定「开原生播放器还是回落站方网页」、
 * 源列表决定「要不要标『取流未接通』」。判错的后果不是显示错，而是拿着 media3 播不了的
 * FLV 地址去 prepare，然后黑屏 5 秒再报一个看不懂的错。它是个纯函数，就该有判据。
 */
class LivePlayTest {

    @Test
    fun `hls 且有地址 = 能播`() {
        assertTrue(LivePlay(url = "https://x/index.m3u8", format = "hls").playable)
    }

    @Test
    fun `flv 一律不能播（media3 不支持）`() {
        assertFalse(LivePlay(url = "https://x/a.flv", format = "flv").playable)
    }

    @Test
    fun `hls 但地址为空 = 不能播`() {
        assertFalse(LivePlay(url = "", format = "hls").playable)
        assertFalse(LivePlay(url = "   ", format = "hls").playable)
    }

    @Test
    fun `未知格式不当作能播`() {
        assertFalse(LivePlay(url = "https://x/a.mp4", format = "mp4").playable)
    }

    @Test
    fun `档位为空不影响可播性`() {
        val p = LivePlay(url = "https://x/index.m3u8", format = "hls", quality = "")
        assertTrue(p.playable)
        assertTrue(p.qualities.isEmpty())
    }
}
