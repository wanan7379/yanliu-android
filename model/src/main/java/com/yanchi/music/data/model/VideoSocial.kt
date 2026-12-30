package com.yanchi.music.data.model

/**
 * 一条弹幕。数据来自 protobuf 的 `seg.so`：XML 接口没有图片弹幕（`action = picture:<url>`）。
 * 颜色统一白字——站点自定义色在暗底视频上看不清。[imageUrl] 取不到图时退回显示 [text]。
 */
data class DanmakuCue(
    val timeMs: Long,
    val text: String,
    val imageUrl: String? = null,
)

/**
 * 一条评论。
 *
 * [platform] 是「bilibili / douyin」，表情包按平台各自的码表翻译，别把 B 站的码当抖音表情名去找。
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
     * 正文里出现过的表情真图：码（`[笑哭]`）→ 图 URL，只放接口真给的。
     * 接口没给就不渲染图，宁可让码留在文字里，也不拿 emoji 假扮。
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

/**
 * 一条待发评论要带的图。界面把字节读好再交下来，`:data` 不碰 `Uri`。
 * 用普通 class 不用 data class：`ByteArray` 的 equals 是引用比较，data class 语义会骗人。
 */
class CommentImage(
    val bytes: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
) {
    val size: Int get() = bytes.size
}

/**
 * 评论写操作（发评论 / 回复 / 点赞）的结果，三种界面处理完全不同：
 * - [Ok]：成功，界面把返回的真评论并进列表，不自己编一条
 * - [NeedLogin]：没登录态或 csrf 过期 —— 提示「去登录」，不是「失败」
 * - [Fail]：接口明确拒绝（风控 / 被删 / 权限），code 与 message 原样报给用户
 */
sealed interface CommentWrite {
    /** [comment] 只在「发评论 / 回复」时有值（B 站 add 接口会把新评论原样回来）；点赞为 null */
    data class Ok(val comment: VideoComment? = null) : CommentWrite
    data class NeedLogin(val message: String) : CommentWrite
    data class Fail(val message: String) : CommentWrite
}
