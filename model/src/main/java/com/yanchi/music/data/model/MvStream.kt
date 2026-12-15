package com.yanchi.music.data.model

/**
 * MV 的可播放地址。
 *
 * B 站的高清（720p/1080p）只在 `fnval=16` 的 dash 里给，而且**音、视频分成两路**：
 * 之前用 `fnval=1` 的 durl 虽然音视频合一，但最高只有 360p —— 这就是「登录了还是 360p」的真因，
 * 不是登录没生效，是取的接口要的就是 360p 那档。
 *
 * 所以这里同时带 videoUrl 与 audioUrl，播放页用 MergingMediaSource 合成一条。
 * 老视频没有 dash 时退回 durl 单文件，audioUrl 为 null。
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
     * 同一条流的备用节点（B 站给的 backupUrl）。
     * 先按第一个地址放，播不起来再自动切这里，不做提前探测——探测要额外花时间，
     * 多数节点本来是通的，白等没意义。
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
