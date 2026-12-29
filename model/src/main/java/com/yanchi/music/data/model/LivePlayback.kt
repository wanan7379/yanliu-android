package com.yanchi.music.data.model

/*
 * 直播「播什么、能不能发、此刻什么状态」这几个纯数据契约。
 *
 * 从 `data/source/LiveSource.kt` 搬到这里（第三刀）：它们原先和 `LiveSource` 接口写在一个文件，
 * 但界面的直播页、弹幕层、控制器全都只用到这几个数据类，并不需要认识「源接口」这件事。
 * 搬进 :model 之后，UI 引用直播播放结果不再跨到 data.source 包，
 * 依赖方向也就只剩「界面 → 模型」这一条。
 */

/**
 * 分区房间的排序键。只收有站点接口实测支撑的：
 * - [HOT] 人气（默认）：B 站 `room/v3/area/getRoomList?sort_type=online`
 * - [LATEST] 最新开播：B 站同一接口 `sort_type=live_time`（2026-12-28 真打：一级/二级分区都 `code=0`，
 *   返回 30 条且顺序与 online 完全不同，逐房 `getRoomBaseInfo` 核对 `live_time` 严格递减）
 *
 * 没探到排序参数的源不要覆盖 `LiveSource.areaSorts`：保持站点默认，不硬造排序。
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
     *
     * 以前源层只用 OkHttp 探测「这条 m3u8 通不通」，而播放器那边是
     * `ExoPlayer.Builder(ctx).build()` 裸建的：同一个 CDN，探测带着 Cookie 和 UA 拿到 200，
     * 播放器裸请求就 403 → 界面上「播放失败 ERROR_CODE_IO_BAD_HTTP_STATUS」（0.24.5 真机反复出现）。
     * 头必须在源层给出来（各站要什么头只有各站知道），播放器只负责照带。
     */
    val headers: Map<String, String> = emptyMap(),
) {
    /**
     * 能不能交给 media3 播。
     *
     * **flv 从 0.23.2 起算能播**：原来这里写死 `format == "hls"`，依据是「media3 没有 FLV 支持」——
     * 那条是 0.22.4 的旧判断，错在只看了 `FlvExtractor` 解音频的老印象。实测 media3 **1.11.1**
     * 的 `androidx.media3.extractor.flv` 里已经有 `VideoTagPayloadReader`，
     * 常量池里是 `AVC_PACKET_TYPE_SEQUENCE_HEADER` / `AVC_PACKET_TYPE_AVC_NALU`，
     * 并且它真的做 AVCC→AnnexB（`nalLength` + `nalStartCode`）—— H.264 的 FLV 能解。
     * `DefaultExtractorsFactory` 默认也带 `FlvExtractor`，不用额外加依赖。
     *
     * 仍然不认的格式（mp4/dash 这类）一律 false，别在外面重复判格式串。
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
