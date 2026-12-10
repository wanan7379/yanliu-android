package com.yanchi.music.data.model

/**
 * MV / 视频条目。
 *
 * 音乐源里只有 B 站能免登录拿到「完整带画面的视频流」，所以 MV 只走 B 站一条线：
 * 搜索用 search/type?search_type=video，播放用 player/playurl&fnval=1（返回音视频合一的 mp4 durl），
 * 而不是 fnval=16 的 dash（那是音、视频分离，得在播放器里合流）。
 */
data class MvItem(
    val id: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val durationMs: Long,
    /** 播放量，界面上按 万/亿 显示 */
    val playCount: Long = 0L,
    /** 来源站，目前恒为 bilibili */
    val sourceId: String = "bilibili",
    /** 付费/会员内容（B 站充电专属、抖音付费短剧等） */
    val paid: Boolean = false,
)
