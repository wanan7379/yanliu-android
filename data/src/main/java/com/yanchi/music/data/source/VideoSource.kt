package com.yanchi.music.data.source

import com.yanchi.music.data.model.CommentPage
import com.yanchi.music.data.model.CommentWrite
import com.yanchi.music.data.model.DanmakuCue
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream

/**
 * 一段视频（B 站的分 P）。中立模型，界面和控制器只认它，不认 `BiliPage`。
 */
data class VideoPart(
    /** 第几 P，从 1 开始，界面上就显示这个序号 */
    val page: Int,
    val cid: Long,
    /** 这一段自己的标题（就是播放页顶上要显示的那行） */
    val part: String,
    val durationMs: Long = 0L,
)

/**
 * 视频能力的契约。**和 [MusicSource] 平行**：那边回答「这首歌怎么放」，这边回答
 * 「这条视频的分P / 弹幕 / 直链 / 评论」。
 *
 * 为什么单开一个接口（念澄 2026-12-27 拍板）：
 * - 以前 `VideoController` 里写的是 `bili()?.pages(mv.id)`、`src.danmaku(...)`、
 *   `DouyinSocial.comments(...)`、`DouyinBarrage.list(...)`、`DouyinWeb.feedJson(...)` ——
 *   控制器同时认识两个具体实现，`DouyinSocial` 还是个 object，绕开接口直接静态调。
 *   结果「视频侧能不能换源」「抖音补齐 mvFeed 之后界面要不要动」这种问题，
 *   每次都得回到 `VideoController` 里逐行判断。
 * - 现在控制器只问 [VideoSource]：B 站实现它有的那几个，抖音实现它有的那几个，
 *   两边都有的（弹幕、评论、回复、取流）用同一套签名。界面里再不该出现
 *   `BilibiliSource`、`DouyinSocial`、`DouyinBarrage`、`DouyinWeb` 这几个名字。
 *
 * 每个方法默认空实现：源没有这个能力就是没有，调用方拿到空/null 继续往下走，
 * 不再按 `sourceId` 硬分派。
 */
interface VideoSource {
    /** 源 id（和 [MusicSource.id] 同一个值，注册表按它取源） */
    val id: String

    /** 评论读不到时给用户的说明：B 站是「没拿到 aid」，抖音是「现签没截到 URL」，别混成一句 */
    val commentFailText: String get() = "评论没读到（原因见运行日志）"

    /**
     * 这个源的 [feed] 慢（要开页面现签）。首屏时先让快源铺屏、慢源后补，
     * 否则一条 2.5 秒的现签会把整个视频流挡住。
     */
    val feedIsSlow: Boolean get() = false

    /**
     * 这个源的评论要**开页面现签**才能读（现在就是抖音）。
     *
     * 这种源的评论不该在「切页/铺屏」时自动拉：一条现签 5–15 秒，还要独占一个常驻
     * WebView，视频流一次切三条就是三份请求互相打断（0.24.9 前的日志里 6 次现签 5 次
     * 超时就是这个）。设 true 之后，界面只在用户**真的打开评论面板**时才拉一次。
     */
    val commentsNeedPage: Boolean get() = false

    /**
     * 分 P。只有 B 站有这个概念，抖音、声明式视频源默认空。
     * 空列表 = 这不是多 P 视频，或者这个源没有分 P 概念。
     */
    suspend fun parts(bvid: String): List<VideoPart> = emptyList()

    /**
     * 取这条视频的可播地址。
     *
     * [videoId] 是平台自己的 id（B 站 bvid、抖音 aweme_id）；[cid] 只对 B 站有效（DASH 要 cid）；
     * [resign] 表示「不要吃缓存，重新签一次」（抖音现签 90 秒后会失效，重签走这条）。
     *
     * 返回 null = 这次没取到（风控 / 版权 / 现签没截到 URL），调用方如实报失败，不编地址。
     */
    suspend fun stream(videoId: String, cid: Long? = null, resign: Boolean = false): MvStream? = null

    /**
     * 弹幕。B 站按 cid 拉 seg.so 分段，抖音按 aweme_id 走它的弹幕接口 —— 统一成
     * 「给 id 和 cid，还我一串 cue」。
     */
    suspend fun danmaku(videoId: String, cid: Long, durationMs: Long = 0L): List<DanmakuCue> = emptyList()

    /**
     * 视频流的一页。B 站是榜单式（`pn` 页码，能续）；抖音是「每次进来换一批」，
     * 没有页码语义 —— [fresh] = true 时要新一批（别复放 30 分钟前那 12 条），[page] 才被无视。
     */
    suspend fun feed(page: Int = 0, size: Int = 20, fresh: Boolean = false): List<MvItem> = emptyList()

    /**
     * 评论第一屏 / 续页。
     *
     * [videoId] 与 [aid] 两个都给：B 站读评论要 aid（`x/v2/reply?oid=<aid>`），
     * 抖音要 aweme_id。让源自己挑能用那个，免得为了统一签名多打一次 view 接口。
     * [cursor] = 0 表示要第一屏；>0 是上一页给的游标。
     */
    suspend fun comments(
        videoId: String,
        aid: Long = 0L,
        cursor: Long = 0L,
        size: Int = 20,
    ): CommentPage? = null

    /**
     * 按平台原生 id 直接取一条元数据（B 站是 BV 号 → view 接口）。
     * 用在「直达某条视频」：别人丢一个 BV 号过来，得先把它变成一条 [MvItem]。
     * 不支持的源返回 null。
     */
    suspend fun byBvid(bvid: String): MvItem? = null

    /** 某条评论下的子回复。rootId 是那条评论自己的 id（`VideoComment.rootId`）。 */
    suspend fun replies(
        videoId: String,
        aid: Long = 0L,
        rootId: String,
        cursor: Long = 0L,
        size: Int = 10,
    ): CommentPage? = null

    /**
     * 预热：这条视频的评论签名多半马上要用，后台先把它截一条进池。
     *
     * 只有「开页面才能拿到签名」的源需要实现（现在就是抖音）。默认空实现 = 本来就不用签名，
     * 预热没有意义。调用方是控制器（视频流铺完一屏之后），界面不认识任何具体源。
     *
     * 实现要自己让路：已有现签在跑就直接放弃（池子马上就有，没必要抢）。
     */
    suspend fun warm(videoId: String) {}

    /**
     * 这个源的评论能不能写（发评论 / 回复 / 点赞）。
     *
     * 默认 false：写操作要和登录态、csrf 绑一起，没接过就是没接过 —— 界面据此决定
     * 是把输入框灰掉还是真的能发，而不是发出去再失败。
     */
    val canWriteComments: Boolean get() = false

    /**
     * 发评论能不能带图。
     *
     * 和 [canWriteComments] 分开：有的源能写字但传不了图（接口没接上传链路）。
     * 界面据此决定输入框旁边有没有那个图片按钮 —— 没有就别摆出来。
     */
    val canPostImages: Boolean get() = false

    /**
     * 点赞 / 取消点赞一条评论（也可以是一条子回复）。
     * [like] = true 点赞，false 取消。没实现能力的源返回 [CommentWrite.Fail]。
     */
    suspend fun likeComment(
        videoId: String,
        aid: Long = 0L,
        rpid: String,
        like: Boolean = true,
    ): CommentWrite = CommentWrite.Fail("这个源不支持点赞")

    /**
     * 发评论或回复。
     *
     * [rootId] 为空 = 在视频下发一条新评论；非空 = 回复那条根评论。
     * [parentId] 给「回复某一条子回复」用（B 站的 root/parent 两段式），
     * 只回复楼时传 null —— 源自己把 parent 补成 root。
     * [images] 只对 [canPostImages] 为 true 的源有意义：源自己先上传再带 id/url 发出去，
     * 上传哪一步失败要如实回 [CommentWrite.Fail] 并写明是上传还是发送。
     */
    suspend fun postComment(
        videoId: String,
        aid: Long = 0L,
        message: String,
        rootId: String? = null,
        parentId: String? = null,
        images: List<com.yanchi.music.data.model.CommentImage> = emptyList(),
    ): CommentWrite = CommentWrite.Fail("这个源不支持发评论")

    companion object {
        /** 「MV」一栏的分类筛选项（B 站分区名）。界面的筛选条读这里，不读某个实现类。 */
        val MV_CATS: List<String> = listOf("推荐", "MV", "翻唱", "演奏", "说唱", "电音", "舞蹈", "现场")
        const val MV_RECOMMEND = "推荐"
    }
}
