package com.yanchi.music.data.source.netease

import com.yanchi.music.data.model.Quality

/**
 * 网易云 `player/url/v1` 回包 → **真实**档位。
 *
 * 单独拎出来是为了能被单测钉住：这段逻辑只有一个使命——**别把「我请求的档」当成「拿到的档」**。
 * 2026-12-27 实测（本机带 MUSIC_U、非 VIP 账号）：
 * - 请求 `lossless` / `hires` / `jymaster`，回包都是 `level=exhigh, br=320000, type=mp3`；
 * - 请求 `standard`，回包 `level=standard, br=128000`；
 * - `pl=0` 的付费曲，全档一起 `code=-110`、`url` 空。
 *
 * 所以：服务端给的 `level` 优先信；没有才按容器与码率推；**`mp3` 永远不算无损**。
 */
internal object NeteaseQuality {

    fun of(level: String?, br: Long, type: String, asked: Quality): Quality {
        if (!level.isNullOrBlank()) {
            Quality.fromNeteaseLevel(level)?.let { return it }
        }
        val t = type.lowercase()
        val losslessContainer = t == "flac" || t == "mp4" || t == "m4a"
        return when {
            losslessContainer && br >= 900_000L -> Quality.LOSSLESS
            br >= 320_000L -> Quality.EXHIGH
            br >= 192_000L -> Quality.HIGH
            br > 0L -> Quality.STANDARD
            else -> asked
        }
    }
}
