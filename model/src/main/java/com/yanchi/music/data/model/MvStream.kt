package com.yanchi.music.data.model

/**
 * MV 的可播放地址。
 *
 * B 站高清（720p/1080p）只在 `fnval=16` 的 dash 里给，而 dash 音视频分两路；
 * `fnval=1` 的 durl 音视频合一但最高 360p。所以同时带 videoUrl 与 audioUrl，
 * 播放页用 MergingMediaSource 合成一条；老视频无 dash 时退回 durl，audioUrl 为 null。
 */
data class MvStream(
    val videoUrl: String,
    val audioUrl: String? = null,
    /** 画质标签，例如 1080p / 720p / 480p / 360p */
    val label: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** 同一个 dash 里能挑的其它档位（播放页的画质入口就用这个，不用再发一次 playurl） */
    val variants: List<MvVariant> = emptyList(),
    /**
     * 同一条流的备用节点（B 站给的 backupUrl）。播不起来再切，不做提前探测：
     * 探测要额外花时间，而多数节点本来是通的。
     */
    val videoBackups: List<String> = emptyList(),
    val audioBackups: List<String> = emptyList(),
    /** 当前 use 的节点是 NodeProbe 真按过（回过 200/206）的：起播探针给它更长的耐心 */
    val pickedByProbe: Boolean = false,
)

/** 一路可选画质：标签 + 视频/音轨直链 */
data class MvVariant(
    val label: String,
    val videoUrl: String,
    val audioUrl: String? = null,
)
