package com.yanchi.music.data.model

/**
 * 一条直播间。中立模型：各站的字段名（`roomid`/`nick`/`thumbnail`）不许漏到界面。
 * 字段只收「卡片上真画得出来」的那几个。
 */
data class LiveRoom(
    /** 站内的房间号（B 站是房间号，不是 uid） */
    val id: String,
    /** 主播 uid（点进个人主页用） */
    val uid: Long = 0L,
    val title: String = "",
    val anchor: String = "",
    val avatar: String = "",
    /** 封面：优先主播自选的 `user_cover`，没有才用系统截帧 */
    val cover: String = "",
    /** 人气值（B 站 `online`）。各站口径不同，只用来排序和显示，不当真实人数 */
    val online: Long = 0L,
    /** 「看过」的人数（B 站 `watched_show.num`），拿不到就是 0 */
    val watched: Long = 0L,
    /**
     * 卡片上第二个数字，含义由 [secondKind] 一起带过来 —— 界面按 kind 换图标，
     * 不按 `sourceId` 分支，也不许把虎牙的热度塞进 `watched` 冒充「看过」。
     * 0 = 这家没这个数，界面整格不画。
     */
    val second: Long = 0L,
    /** [second] 的含义；[LiveSecond.NONE] = 没有第二个数字 */
    val secondKind: LiveSecond = LiveSecond.NONE,
    /** 分区名（B 站 `areaName` / 搜索里的 `cate_name`），用来做筛选 chip */
    val area: String = "",
    /**
     * 这条来自哪个源。各站房间号会撞，缺了来源只能靠猜。
     * 故意不给默认值：默认 "bilibili" 会让漏传的新源静默挂到 B 站取流上，报错与真实原因无关。
     */
    val sourceId: String,
    /**
     * 在播状态：`ON` = 直播中，`OFF` = 未开播，`ROUND` = 轮播；空串 = 这个源没给 / 还不知道。
     * 列表接口只回在播房时留空，别把「没给」当成未开播。
     */
    val liveStatus: String = "",
    /** 本场开播时间（epoch ms）；0 = 不知道 / 未开播 */
    val startedAt: Long = 0L,
) {
    companion object {
        const val STATUS_ON = "ON"
        const val STATUS_OFF = "OFF"
        const val STATUS_ROUND = "ROUND"
    }
}

/**
 * 卡片第二个数字的口径。各站给的东西不一样，宁可分开说明也不合并成一个「人气」：
 *
 * - [WATCHED] B 站 `watched_show.num`：累计看过的人数（列表页就有）
 * - [ACTIVITY] 虎牙 `activityCount`：活动热度，与 `totalCount` 是两个口径（同房间实测 407万 / 293万）
 * - [LIKE] 抖音 `like_count`：本场点赞（未在真机验过）
 *
 * 站方没这个数就留 [NONE]，界面不画那一格。
 */
enum class LiveSecond { NONE, WATCHED, ACTIVITY, LIKE }
