package com.yanchi.music.data.model

/**
 * 一条弹幕。
 *
 * 数据来自 `x/v2/dm/web/seg.so`（protobuf，见 `DanmakuProto`），不是老的 XML 接口：
 * XML 里只有「时间/模式/字号/颜色/正文」，而 B 站现在把「表情弹幕」做成 **图片** 发
 * （`action = picture:<url>`），只有 protobuf 那条能读到。
 *
 * 颜色仍统一白字：B 站自定义色太杂，在暗底视频上反而看不清。
 * [imageUrl] 非空的是图片弹幕（如 `[前方高能]`），图下不下来时退回显示 [text]。
 */
data class DanmakuCue(
    val timeMs: Long,
    val text: String,
    val imageUrl: String? = null,
)

/**
 * 一条评论（目前只有 B 站能免登录读，抖音要 a_bogus 现签，见 `platform`）。
 *
 * [platform] 是「bilibili / douyin」，表情包按平台各自的码表翻译，别把 B 站的 `[doge]`
 * 当成抖音的表情名去找。
 */
data class VideoComment(
    val id: String,
    val user: String,
    val avatar: String?,
    val text: String,
    val likes: Int,
    /** 发帖时间（秒），列表里显示成「3 天前」 */
    val timeSec: Long,
    val platform: String = "bilibili",
    /** 子回复条数：>0 时列表里显示「展开 N 条回复」 */
    val replyCount: Int = 0,
    /** 取子回复用的 root（就是这条自己的 rpid） */
    val rootId: String = "",
    /** B 站用户 mid：>0 才能点开 UP 主页 */
    val userMid: Long = 0L,
    /** 抖音用户 sec_uid：非空才能点开抖音主页 */
    val userSecUid: String = "",
    /**
     * 正文里出现过的表情真图：码（`[笑哭]`）→ 图 URL（B 站 `content.emote` 原样带来的）。
     * 只放接口真给的，接口没给就不渲染图，宁可让码留在文字里，也不拿 emoji 假扮。
     */
    val emotes: Map<String, String> = emptyMap(),
)

/** 一页评论：列表 + 总数 + 下一页游标（B 站 reply/main 用 next 游标，不是页码） */
data class CommentPage(
    val list: List<VideoComment> = emptyList(),
    val total: Int = 0,
    val next: Long = 0L,
    val end: Boolean = true,
)
