package com.yanchi.music.data.source

import com.yanchi.music.data.model.LivePlay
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

    /**
     * 0.23.2 改了这条断言。原来写的是「flv 一律不能播」，依据是 0.22.4 那句
     * 「media3 没有任何官方 FLV 支持」—— 那条只在 `FlvExtractor` 只解音频的年代成立。
     * 实测 media3 **1.11.1**：`androidx/media3/extractor/flv/VideoTagPayloadReader`
     * 带 `AVC_PACKET_TYPE_SEQUENCE_HEADER` / `AVC_PACKET_TYPE_AVC_NALU`，
     * 并且真的做 AVCC→AnnexB（`nalLength` + `nalStartCode`），H.264 的 FLV 能解；
     * `DefaultExtractorsFactory` 默认也带 `FlvExtractor`。
     * 所以判定从「格式是 hls」放宽成「格式是 hls 或 flv」。
     */
    @Test
    fun `flv 能播（media3 1_11_1 起 FlvExtractor 支持 AVC）`() {
        assertTrue(LivePlay(url = "https://x/a.flv", format = "flv").playable)
    }

    @Test
    fun `flv 但地址为空也不能播`() {
        assertFalse(LivePlay(url = "", format = "flv").playable)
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
