package com.yanchi.music.data.model

/**
 * 一个「榜」的自我介绍：只说是什么、属于谁，不带歌。曲目另外拉（`MusicSource.chartSongs`），
 * 因为要先能列出「有哪些榜」再让用户点进去。
 *
 * [sourceId] 必须写清：榜挂了不等于歌能播，播放器按 `Song.sourceId` 决定用哪个源取流。
 */
data class ChartBrief(
    /** 这个源内部的榜标识，例如酷狗 `8888` / QQ `26` */
    val id: String,
    /** 给人看的名字：TOP500 / 热歌榜 / 飙升榜 */
    val name: String,
    /** 这个榜属于哪个源，取流时按它走 */
    val sourceId: String,
    /** 榜单封面（可选，大多数接口不直接给） */
    val coverUrl: String? = null,
)
