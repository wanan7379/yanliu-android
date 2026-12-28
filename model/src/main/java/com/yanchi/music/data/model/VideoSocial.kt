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

/**
 * 一条待发评论要带的图。
 *
 * 为什么由界面把字节读好再交下来：`Uri` 是 Android 的东西，`:data` 不该碰。
 * 源拿到的就是「能直接塞进 multipart 的原始字节 + 像素尺寸」，
 * 各站再从这份原始数据里取自己要的（B 站要宽高，别家可能要 file_id）。
 *
 * 用普通 class 不用 data class：`ByteArray` 的 equals 是引用比较，
 * 生成出来的 data class 语义会骗人。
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
 * 评论写操作（发评论 / 回复 / 点赞）的结果。
 *
 * 三种分开说，因为界面要做的事完全不同：
 * - [Ok]：成功，界面自己把结果并进列表（发评时带回来的那条评论就是真评论，不自己编一条假的）
 * - [NeedLogin]：没登录态或 csrf 过期 —— 提示「去登录」，不是「失败」
 * - [Fail]：接口明确拒绝（风控 / 被删 / 权限），把 code 和 message 原样报给用户
 *
 * 以前评论区只有一个「发评论要登录态，这版只读」的写死文案，就是因为
 * 这三种情况在结构上分不开。念澄 2026-12-27：评论、回复、点赞都要接。
 */
sealed interface CommentWrite {
    /** [comment] 只在「发评论 / 回复」时有值（B 站 add 接口会把新评论原样回来）；点赞为 null */
    data class Ok(val comment: VideoComment? = null) : CommentWrite
    data class NeedLogin(val message: String) : CommentWrite
    data class Fail(val message: String) : CommentWrite
}
