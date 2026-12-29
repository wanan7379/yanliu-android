package com.yanchi.music.data.source.bilibili

/**
 * B 站那几个「北京时间字符串」的解析口径，一处写成、两处用（`getRoomBaseInfo.live_time`
 * 与 `dM/gethistory` 的 `timeline`，格式都是 `yyyy-MM-dd HH:mm:ss`）。
 *
 * 单独抽出来的原因：历史弹幕在 [BilibiliDanmaku] 里解析，房间在播时间在
 * `BilibiliLiveSource` 里解析，两边要保证同一个时间点的毫秒数完全一致，
 * 否则「进房首屏那几条弹幕」和「本场开播时间」会差一个时区。
 *
 * `0000-00-00 00:00:00`（未开播）与非法串一律回 0。
 */
internal fun biliLiveTime(raw: String?): Long {
    val s = raw?.trim().orEmpty()
    if (s.length != 19 || s.startsWith("0000")) return 0L
    return runCatching {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
            isLenient = false
        }
        fmt.parse(s)?.time ?: 0L
    }.getOrDefault(0L)
}
