package com.yanchi.music.ui.format

import java.util.Locale

/**
 * 界面上的数字/时长怎么念，全工程只留这一份。
 * 之前发现页/搜索页/视频页各写一遍，同一个 12,345 播放量在三个页面显示成「1.2万」「1万」「1.2万」。
 */

/** 播放量、点赞数：≥1 亿用「亿」，≥1 万用「万」（保留一位小数），0 显示 0 */
fun formatCount(n: Long): String = when {
    n >= 100_000_000L -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
    n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
    else -> n.toString()
}

/**
 * 视频卡片上那行数据：`12.3万 播放 · ♥ 4567`。
 *
 * 为什么不是「播放量永远画」：抖音 web feed 的 `play_count` 恒为 0（字段在、值是 0），
 * 硬画就是每条都写「0 播放」，比不画更糟。所以规则是**哪个有就画哪个**：
 * B 站两个都有 → 「12.3万 播放 · ♥ 4567」；抖音只有点赞 → 「♥ 1.8万」；都没有 → 空串
 * （调用方回退成只画时长）。点赞永远不冒充播放，位置换了但标签没换。
 */
fun formatVideoStat(play: Long, like: Long): String {
    val parts = ArrayList<String>(2)
    if (play > 0) parts += formatCount(play) + " 播放"
    if (like > 0) parts += "♥ " + formatCount(like)
    return parts.joinToString(" · ")
}

/**
 * MV / 视频时长：mm:ss，超过一小时给 h:mm:ss。
 * 拿不到时长（0 或负数）给「--:--」——以前发现页会显示成 0:00，看着像一秒的视频。
 */
fun formatMvDuration(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val total = ms / 1000
    val m = total / 60
    val s = total % 60
    return if (m >= 60) String.format(Locale.US, "%d:%02d:%02d", m / 60, m % 60, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

/**
 * 播放/历史里的时间点：mm:ss，超过一小时 h:mm:ss；0 或负数给 0:00。
 * 之前 `PlaybackBar.fmtTime` 和 `AppScaffold.fmtClock` 各写一份，口径一样却不共用，
 * 改一处另一处就悄悄不同步——现在只剩这一份。
 */
fun formatPlayTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
