package com.yanchi.music.data.source

import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import kotlinx.coroutines.flow.Flow

/**
 * 分区房间的排序键。只收有站点接口实测支撑的：
 * - [HOT] 人气（默认）：B 站 `room/v3/area/getRoomList?sort_type=online`
 * - [LATEST] 最新开播：B 站同一接口 `sort_type=live_time`（2026-12-28 真打：一级/二级分区都 `code=0`，
 *   返回 30 条且顺序与 online 完全不同，逐房 `getRoomBaseInfo` 核对 `live_time` 严格递减）
 *
 * 没探到排序参数的源不要覆盖 [LiveSource.areaSorts]：保持站点默认，不硬造排序。
 */
object LiveSort {
    const val HOT = "hot"
    const val LATEST = "latest"
}

/**
 * 直播能力的契约。**和 [MusicSource] / [VideoSource] 平行**，但故意不继承任何一个：
 * 直播源不是音乐源（不能往热歌池交歌、不该出现在「音乐主力源」候选里），
 * 也不是视频源（没有分P/弹幕/取流这套东西）。
 *
 * 为什么单开一个接口（念澄 2026-12-27：以后还要接别的直播源）：
 * - 直播页只问 [LiveSource] 要「推荐流一页」「搜一页」，不问注册表里那个具体的类；
 *   以后接虎牙/斗鱼，只是 `SourceRegistry.registerLive(...)` 多一行，界面一行不动。
 * - 每个方法默认空实现：源没有这个能力就是没有，拿空继续走，不按 id 硬分派。
 */
interface LiveSource {

    /** 源 id。和它的音乐/视频源同 id 时**共用同一个开关**（B 站关了就都不出） */
    val id: String

    /** 界面上显示的名字（「这是哪个站的直播间」用） */
    val liveName: String

    /**
     * 这个源能不能给原生播放地址。**只影响提示文案，不参与播放决策**
     * （播不播得动一律以 [play] 实际返回的 [LivePlay.playable] 为准）。
     * false = 进房只能走站方网页，别在界面上写「高清原生」这种会被打脸的话。
     */
    val nativePlay: Boolean get() = false

    /**
     * 有没有「按关键词搜直播间」这项能力。默认 false。
     *
     * **为什么要有这个位**：`search` 的默认实现也回空列表，中间层和界面都分不清
     * 「搜了，站内没有这个人」和「这个源压根没实现搜索」。2026-12-30 截图里搜一个抖音主播，
     * 界面说「问过的 4 个直播源都没有直播间在播」—— 实际只有 2 个源真去搜了。
     */
    val searchable: Boolean get() = false

    /**
     * 有没有分区树（[areas]）。默认 false。分区筛选只列这几家，别家的房间只在「推荐」里出现。
     */
    val hasAreas: Boolean get() = false

    /**
     * 推荐流一页。`page` 从 0 起。
     * 换一批式的源（没有真页码）在第 0 页之后返回空即可，中间层会把它当「到底」。
     */
    suspend fun recommend(page: Int = 0, size: Int = 30): List<LiveRoom> = emptyList()

    /**
     * 按关键词搜直播间。`page` 从 0 起。
     * 搜不到就空列表，不抛；没法搜的源（接口要登录/要签名）直接留默认空。
     */
    suspend fun search(keyword: String, page: Int = 0, size: Int = 30): List<LiveRoom> = emptyList()

    /**
     * 我关注的主播直播间。默认空 = 这个源没有关注能力。
     * 不抛：没登录 / 接口挂了都回空，本地关注表仍由上层兜着显示。
     */
    suspend fun followed(): List<LiveRoom> = emptyList()

    /**
     * 关注 / 取消关注一个直播间。默认 false = 这个源不支持站点侧关注。
     * 只负责站点同步；本地关注表由上层先写，不靠返回值决定界面状态。
     */
    suspend fun setFollow(roomId: String, on: Boolean): Boolean = false

    /**
     * 轻量查一个房间此刻是否在播：true=在播，false=未开播/轮播，null=查不到。
     * 只给前台开播轮询用，默认从 [state] 推，源不支持就是 null。
     */
    suspend fun isLive(roomId: String): Boolean? = state(roomId)?.isLive

    /**
     * 一个房间此刻的状态：在播态 / 开播时间 / 人气。
     * 默认 null = 这个源不支持（列表接口给不了 / 没实现）。
     */
    suspend fun state(roomId: String): LiveState? = null

    /**
     * 批量问开播状态（前台轮询用）。默认空 = 这个源不支持批量，中间层会退化成逐个问。
     *
     * 两个约定，都是踩过的：
     * 1. **查不到的房间不要塞进返回值**。塞 `false` 等于告诉上层「他下播了」，
     *    房间被删、被限流、id 写错都会变成一次误报的下播状态，基线一乱下次开播就提醒不出来。
     * 2. key 用**请求里那个 id**（不是站方内部 id），上层按 `sourceId:id` 直接拼。
     *
     * B 站实测（2026-12-30）：`getRoomBaseInfo` 只认重复 query 参数
     * （`room_ids=1&room_ids=2…`），逗号分隔返回 `code=-400`；50 个一次 267ms。
     * 也就是说 100 个关注房间从「100 次 × 240ms 限速 ≈ 24s」压成「2 次 ≈ 0.5s」。
     */
    suspend fun states(roomIds: List<String>): Map<String, LiveState> = emptyMap()

    /**
     * 分区树（一级 + 它下面的二级，摊平成一个列表也行、按 [LiveArea.parentId] 认父子）。
     * 没有分区概念的源留空：界面不会画那排 chip，只走推荐 + 搜索。
     */
    suspend fun areas(): List<LiveArea> = emptyList()

    /**
     * 这个源的分区房间支持哪些 [LiveSort] 键。空 = 只有站点默认排序，界面不画「人气 / 最新」切换。
     */
    val areaSorts: List<String> get() = emptyList()

    /**
     * 按分区要直播间一页。`parentId` 一级分区，`areaId` 二级分区（空 = 这个一级下的全部）。
     * `sort` 传 [LiveSort] 里的键；不支持的源保持自己的默认排序，不伪造顺序。
     * 默认空 = 这个源不支持分区筛选，中间层会把它跳过。
     */
    suspend fun areaRooms(
        parentId: String,
        areaId: String = "",
        page: Int = 0,
        size: Int = 30,
        sort: String = LiveSort.HOT,
    ): List<LiveRoom> = emptyList()

    /**
     * 取一个能直接喂给播放器的地址。
     *
     * 默认 null = 这个源现在拿不到可播地址（要签名/要登录/没实现），
     * 界面回落到「站方网页兜底」，不是报错也不是空白。
     *
     * [quality] 是 [LiveQuality.key]，空 = 让源自己挑它能给的最高档。
     * `format = "hls"` 与 `"flv"` **两种都能原生播**（media3 1.11.1 的 FlvExtractor
     * 能做 AVCC→AnnexB，见 `LivePlay.playable`）；其它格式照实返回，由界面决定回落。
     */
    suspend fun play(roomId: String, quality: String = ""): LivePlay? = null

    /**
     * 这个房间的**站方网页地址**，给「取不到直链」时的兜底用。
     *
     * 为什么放在源上而不是界面里：地址形态是站点自己的事（B 站 `live.bilibili.com/{room}`、
     * 虎牙 `huya.com/{room}`、斗鱼 `douyu.com/{room}`），界面按 `sourceId` 写 `when` 就是在认站。
     * 默认空 = 这个源没有可回落的网页，界面直说「这个源没有网页地址」，不自己拼一个可能 404 的。
     */
    fun webUrl(roomId: String): String = ""

    /**
     * 这个房间的直播弹幕。**默认 null = 这个源还没有弹幕能力**，界面就不画弹幕层。
     *
     * 为什么返回 `Flow` 而不是 `suspend fun`：直播弹幕是长连接持续推的，
     * 不是「问一次给一页」。`Flow` 天然可以 `cancel` —— 退出直播间时 collect 一停，
     * 下面的 WebSocket 就该跟着关（实现里用 `awaitClose` 保证）。
     *
     * 为什么不在界面里判「B 站才拉弹幕」：那又是界面认站。哪个源有弹幕由源自己说。
     *
     * 失败约定：**不抛**。连接断了就 `retryWhen` 自己重连（实现里带退避），
     * 真接不上就让流安静结束，界面停在已有几条上，不闪红字 ——
     * 弹幕是锦上添花，不能因为它坏了让整个直播间看起来是坏的。
     */
    fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? = null

    /**
     * 这个源能不能**替用户发**弹幕。false = 界面不画输入条（画了就是个点了没反应的摆设）。
     *
     * 和 [danmakuFlow] 分开而不是绑在一起：能收不一定能发（虎牙/斗鱼的收都还没通，
     * B 站是收已通、发要有登录态），界面按这两条各自判断。
     */
    val danmakuSendable: Boolean get() = false

    /**
     * 发弹幕的字数上限（按**码位**算，一个 emoji 算一个）。
     *
     * 这个值必须跟站方一致：B 站网页输入框就是 100 字，写 20 只会让用户少打 80 个字，
     * 而站方并不会因此更安全；写超了反而是源侧被 `1003212` 退回。
     */
    val danmakuMaxLen: Int get() = 100

    /**
     * 这个房间能用的**平台表情**（图片表情）。空 = 只有文字。
     *
     * 为什么要按房间问：B 站的表情包分「官方」「房间专属」「装扮」三类，房间不同内容不同，
     * 且发送时要带 `emoticon_unique`——名字一样但 unique 不一样，发出去是另一张图。
     */
    suspend fun emoticons(roomId: String): List<LiveEmoticon> = emptyList()

    /**
     * 发一条弹幕。默认 [DanmakuSendResult.Unsupported]，界面据此不显示输入条。
     *
     * 失败约定：**不抛**，把站点返回的 code 翻成人话放在 [DanmakuSendResult.Failed.message]，
     * 由界面直接显示 —— 弹幕发送失败的提示要具体（未登录 / CSRF 过期 / 太长了 / 太快了），
     * 一句「发送失败」对用户没有任何帮助。
     */
    suspend fun sendDanmaku(roomId: String, text: String): DanmakuSendResult =
        DanmakuSendResult.Unsupported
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

/** 一个档位。`key` 原样传给 [LiveSource.play] */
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
