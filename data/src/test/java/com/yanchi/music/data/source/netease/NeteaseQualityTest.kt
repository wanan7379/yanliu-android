package com.yanchi.music.data.source.netease

import com.yanchi.music.data.model.Quality
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 钉住「真实档位」这段：拿到的档必须来自回包，不许拿请求档冒充。
 * 数据全部来自 2026-12-27 本机真实回包（有效 MUSIC_U，但账号 vipType=0）。
 */
class NeteaseQualityTest {

    @Test
    fun server_level_wins() {
        assertEquals(Quality.LOSSLESS, NeteaseQuality.of("lossless", 999_000, "flac", Quality.LOSSLESS))
        assertEquals(Quality.EXHIGH, NeteaseQuality.of("exhigh", 320_000, "mp3", Quality.LOSSLESS))
        assertEquals(Quality.STANDARD, NeteaseQuality.of("standard", 128_000, "mp3", Quality.STANDARD))
    }

    @Test
    fun asked_lossless_but_got_mp3_320k_is_exhigh() {
        // 真实回包：请求 jymaster，回来 level=exhigh br=320000 type=mp3
        assertEquals(Quality.EXHIGH, NeteaseQuality.of("exhigh", 320_000, "mp3", Quality.JYMASTER))
        // 就算 level 缺失，mp3 容器也不许算无损
        assertEquals(Quality.EXHIGH, NeteaseQuality.of(null, 320_000, "mp3", Quality.LOSSLESS))
        assertEquals(Quality.EXHIGH, NeteaseQuality.of(null, 1_411_000, "mp3", Quality.LOSSLESS))
    }

    @Test
    fun lossless_needs_flac_container() {
        assertEquals(Quality.LOSSLESS, NeteaseQuality.of(null, 1_000_000, "flac", Quality.LOSSLESS))
        assertEquals(Quality.LOSSLESS, NeteaseQuality.of(null, 900_000, "m4a", Quality.LOSSLESS))
        // flac 容器但码率只有 320k：转封装假无损，仍按码率报极高
        assertEquals(Quality.EXHIGH, NeteaseQuality.of(null, 320_000, "flac", Quality.LOSSLESS))
    }

    @Test
    fun low_bitrate_reports_down() {
        assertEquals(Quality.STANDARD, NeteaseQuality.of(null, 128_000, "mp3", Quality.EXHIGH))
        assertEquals(Quality.HIGH, NeteaseQuality.of(null, 192_000, "mp3", Quality.EXHIGH))
    }

    @Test
    fun unknown_falls_back_to_asked() {
        assertEquals(Quality.HIRES, NeteaseQuality.of("weird-level", 0, "", Quality.HIRES))
    }
}
