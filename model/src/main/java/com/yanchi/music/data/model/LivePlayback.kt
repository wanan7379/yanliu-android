package com.yanchi.music.data.model

/** 直播的纯数据契约：播什么、能不能发、此刻什么状态。 */

/**
 * 分区房间的排序键。只收站点接口实测支持的：
 * - [HOT] 人气（默认）：B 站 `sort_type=online`
 * - [LATEST] 最新开播：B 站 `sort_type=live_time`（返回顺序与 online 完全不同）
 *
 * 没探到排序参数的源别覆盖 `LiveSource.areaSorts`，不硬造排序。
 */
object LiveSort {
    const val HOT = "hot"
    const val LATEST = "latest"
}

/**
 * 一条平台表情。
 *
 * [code] 是弹幕文本里的占位码（B 站形如 `[dog]`／`[大笑]`），**列表里就是拿它替换成图**；
 * [unique] 是发送时必须带的服务端唯一键；[url] 已统一成 https（CDN 只给 http 的会被拦）。
 */
data class LiveEmoticon(val code: String, val url: String, val unique: String)

/** 发弹幕的结果。只有三种：成功、失败（带人话原因）、这个源不支持发 */
sealed interface DanmakuSendResult {
    data object Ok : DanmakuSendResult
    data class Failed(val message: String) : DanmakuSendResult
    data object Unsupported : DanmakuSendResult
}

/**
 * 一条可播地址。**只描述「能喂给 ExoPlayer 的东西」**，不掺站点字段。
 *
 * [format] 目前只有两种值：`hls` 与 `flv`，**两种都能原生播**。
 */
data class LivePlay(
    val url: String,
    val format: String,
    /** 这条地址对应的档位标签，如「原画」「流畅」 */
    val quality: String = "",
    /** 这个房间还能切哪些档位；空 = 这个源不给档位 */
    val qualities: List<LiveQuality> = emptyList(),
    /** 取自哪条线路（B 站 CDN / 虎牙 HS·TX，只进日志与排查） */
    val line: String = "",
    /**
     * 播放这条地址必须带的请求头（Referer / User-Agent / Cookie）。
     * 源层探测带 Cookie 能 200，播放器裸请求就 403，所以头必须由源给出、播放器照带。
     */
    val headers: Map<String, String> = emptyMap(),
) {
    /**
     * 能不能交给 media3 播。hls 与 flv 都行（media3 1.11.1 的 FlvExtractor 能解 H.264 FLV）；
     * mp4/dash 一律 false，别在外面重复判格式串。
     */
    val playable: Boolean get() = (format == "hls" || format == "flv") && url.isNotBlank()
}

/** 一个档位。`key` 原样传给 `LiveSource.play` */
data class LiveQuality(val key: String, val label: String)

/**
 * 一个房间此刻的状态快照（在播 / 未开播 / 轮播 + 开播时间 + 人气）。
 * `liveStatus` 口径与 [LiveRoom.liveStatus] 一致；空串 = 没查到状态。
 */
data class LiveState(
    val liveStatus: String = "",
    val startedAt: Long = 0L,
    val online: Long = 0L,
) {
    val isLive: Boolean?
        get() = when (liveStatus) {
            LiveRoom.STATUS_ON -> true
            LiveRoom.STATUS_OFF, LiveRoom.STATUS_ROUND -> false
            else -> null
        }
}
