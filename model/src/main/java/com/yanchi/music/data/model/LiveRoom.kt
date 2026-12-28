package com.yanchi.music.data.model

/**
 * 一条直播间。中立模型：B 站、以后接的虎牙/斗鱼/YouTube Live 都摊成这个样子，
 * 界面只认它，不认某个站的字段名（B 站的 `roomid`/`uname`/`user_cover`、
 * 别家的 `roomId`/`nick`/`thumbnail` 不许漏到界面）。
 *
 * 字段取舍按「卡片上真画得出来」来定：封面、标题、主播名 + 头像、人气、看过、分区名。
 * B 站还有一堆 `is_bn`/`is_tv`/`short_id`/`rank_index` 这类东西，界面用不上，不进模型。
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
    /** 分区名（B 站 `areaName` / 搜索里的 `cate_name`），用来做筛选 chip */
    val area: String = "",
    /**
     * 这条来自哪个源。各站房间号会撞，缺了来源就只能靠猜。
     *
     * **故意不给默认值**：原来默认 "bilibili"，等于「忘了传就当 B 站」——
     * 以后加新直播源漏传一次，整个房间会静默挂到 B 站的取流逻辑上，
     * 报出来的是「B 站取流失败」，跟真实原因毫无关系。造房间的只有各源
     * 自己的 mapper，本来就都写着 `sourceId = id`，去掉默认值不产生任何改动。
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
