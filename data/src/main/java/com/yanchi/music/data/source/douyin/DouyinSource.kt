package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.CommentPage
import com.yanchi.music.data.model.DanmakuCue
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceSpec
import com.yanchi.music.data.source.VideoSource

/**
 * 抖音（视频推荐流）。
 *
 * 它不是一个能按关键词搜歌的源，所以 [search] 一律空、[resolveStream] 一律 null；
 * 真正的取数在 `DouyinWeb.feedJson()` 里由页面自己现签，解析在 [DouyinFeed]。
 * 注册成 [MusicSource] 只为一件事：让「内容源」里有它自己的开关行，
 * 开关的 key 一直是 `soda`（视频流那边读的就是 `SourceToggle.isEnabled("soda")`），
 * 以前没有这一行，用户在界面上关不掉它。
 */
class DouyinSource : MusicSource, VideoSource {

    companion object {
        /** 开关 key、注册 id、视频流那边读的也是这一个 */
        const val ID = "soda"
    }

    override val id = ID
    override val displayName = "抖音"
    override val kinds: Set<MediaKind> = setOf(MediaKind.VIDEO)
    override val spec = SourceSpec(
        id = ID,
        displayName = "抖音",
        kinds = setOf(MediaKind.VIDEO),
        group = SourceSpec.GROUP_PLATFORM,
        note = "视频推荐流：tab/feed 由隐藏 WebView 在页面内现签（实测 200 / 20 条），不是关键词搜索源；" +
            "汽水音乐的搜索接口要独立签名，未接",
        login = true,
    )

    /** 现签一次推荐流，供「内容源」的试一下与视频流共用 */
    suspend fun feed(count: Int = 20): DouyinFeed.Result? {
        val raw = DouyinWeb.feedJson(count) ?: run {
            YLog.w("douyin", "feed 没拿到（WebView 现签失败 / 未登录 / 风控）")
            return null
        }
        return DouyinFeed.parse(raw)
    }

    /**
     * 批量实测里跳过它：这条要起隐藏 WebView 现签 10–20 秒，混在「全部测一下」里
     * 会把整轮拖成龟速，还会占住身份池。它有自己的「试一下」按钮，按需跑。
     */
    override val probeInBatch: Boolean get() = false

    /**
     * 这一句不能套通用模板：抖音没有关键词搜索，写成「直链实时解析」
     * 会让人以为它是个普通音源。
     */
    override fun statusLine(state: com.yanchi.music.core.auth.AuthProbe.State): String =
        when (state) {
            com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                "视频推荐流 · 页面内现签（不搜歌）"
            com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                "视频推荐流 · 抖音登录已过期，现签会被挡"
            else -> "视频推荐流 · 未登录，现签可能被挡"
        }

    /**
     * 「测一下」= 让页面现签一次 feed，看条目数。
     *
     * 抖音没有「按关键词搜歌」，通用探针拿「周杰伦 晴天」去问永远是 0 条，
     * 界面上就成了「✓ 通但 0 条」——把「不支持」说成「没数据」，结论正好反了。
     */
    override suspend fun selfProbe(budgetMs: Long): String? {
        val t0 = System.currentTimeMillis()
        val raw = kotlinx.coroutines.withTimeoutOrNull(25_000) { DouyinWeb.feedJson(20) }
            ?: return "✗ 超时（现签要 10–20s）"
        val ms = System.currentTimeMillis() - t0
        val r = DouyinFeed.parse(raw)
        return if (r.items.isEmpty()) "✗ feed 0 条（未登录或被风控） · ${ms}ms"
        else "✓ ${r.items.size} 条 · ${ms}ms"
    }

    /** 视频推荐流没有关键词搜索，别让聚合搜索把它当空结果源反复打 */
    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()

    /**
     * 视频搜索：抖音的 `a_bogus` **跟关键词绑死**，换一个词就废，所以只能让页面自己搜一次，
     * 也拿不到第二页 —— 第 1 页之后返回空，中间层会把它当「到底」，
     * 视频搜索的续页只能靠 B 站顶（这一点以前写在 `SearchController` 的注释里，现在归到源上）。
     */
    override suspend fun videoSearch(keyword: String, page: Int, size: Int, mvOnly: Boolean): List<MvItem> =
        // 抖音不补后缀：它的搜索不支持「MV」这种范围限定，多一个字反而搜不到东西
        if (page > 0) emptyList() else DouyinSocial.searchVideos(keyword, 1, size)

    /** 发现页「MV」一栏：现签一次 `tab/feed`，只有第一页（换一批靠重新现签，不靠页码） */
    override suspend fun mvFeed(page: Int, size: Int): List<MvItem> =
        if (page > 0) emptyList() else feed(size)?.items.orEmpty()

    /** 视频直链由视频流那条链路自己取（`MusicViewModel` 按 `mv.sourceId == "douyin"` 走现签） */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null

    override suspend fun lyric(song: Song): String? = null

    override fun supportedQualities(): List<Quality> = emptyList()

    // ===== VideoSource 契约：抖音有的就实现，没有的分P留默认（空） =====

    /**
     * 现签出来的直链缓存（aweme_id -> url）。
     * 以前这张表在 `VideoController` 里，叫 `douyinPlays` —— 控制器凭什么替抖音记直链。
     * 现在归抖音自己：feed 时顺手记下，取流时先查这里，查不到才重新现签。
     */
    private val plays = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 抖音没有分 P 这个概念，[VideoSource.parts] 用默认空实现 */

    override suspend fun danmaku(videoId: String, cid: Long, durationMs: Long): List<DanmakuCue> =
        runCatching { DouyinBarrage.list(videoId) }.getOrNull().orEmpty()

    /**
     * 视频流一页。抖音没有页码语义：`page > 0` 一律空（跟 [mvFeed] 一个口径），
     * 换一批靠 [fresh] 重新现签，不靠翻页。
     * 拿到的直链同时并进条目（`directUrl`）和内部缓存，控制器不用再自己维护 map。
     */
    /**
     * 评论没读到时的说法。**不是一个常量了**：按 [DySelfCheck] 的结果分开讲。
     *
     * 以前不管什么原因都回一句「签名 URL 没截到（WebView 没跑起来或风控）」，
     * 用户看完不知道该干什么，我也只能靠猜（0.22.3 就把「缺 UIFID」猜成了「签名不够快」）。
     */
    override val commentFailText: String get() = DySelfCheck.failText()

    /** 评论要开页面现签（一条 5–15 秒）：只在用户打开评论面板时拉，不随切页自动拉 */
    override val commentsNeedPage: Boolean = true

    /** 现签要开页面，2.5 秒起：首屏让 B 站先铺，这一批后补 */
    override val feedIsSlow: Boolean = true

    override suspend fun feed(page: Int, size: Int, fresh: Boolean): List<MvItem> {
        // fresh = 翻页要新一批，这时页码无意义；首屏只有第 0 页有内容
        if (page > 0 && !fresh) return emptyList()
        val raw = runCatching { DouyinWeb.feedJson(size, fresh = fresh) }.getOrNull() ?: return emptyList()
        val r = DouyinFeed.parse(raw)
        r.playUrls.forEach { (k, v) -> plays[k] = v }
        r.items.forEach { item -> item.directUrl?.let { plays[item.id] = it } }
        return r.items.map { it.copy(directUrl = it.directUrl ?: r.playUrls[it.id]) }
    }

    /**
     * 评论签名预热。
     *
     * 评论是视频流里最常点的入口，而它的签名只能靠开一次页面截 —— 用户点开面板才开始等，
     * 平均 5–8 秒。这里在他还在看视频的时候先截一条放进池子（`DySignPool` 的
     * `comment/list` key），点开评论时直接复放，不开页。
     *
     * 三条自我约束：
     * 1. 池里已经有就不做（30 分钟内的签名照样能用）；
     * 2. 现签闸被别人占着就放弃（说明 feed 正在开页，抢过来只会两个都慢）；
     * 3. 只等 12 秒（预热是「顺便」，不是「必须」，超时就当没做）。
     */
    override suspend fun warm(videoId: String) {
        if (videoId.isBlank()) return
        if (DySignPool.get("comment/list") != null) {
            YLog.i("douyin", "评论签名池里已有，预热跳过")
            return
        }
        if (!DySignPool.gate.tryLock()) {
            YLog.i("douyin", "现签闸被占着，预热让路")
            return
        }
        try {
            val t0 = System.currentTimeMillis()
            val got = runCatching {
                DouyinWeb.signed(
                    "https://www.douyin.com/video/$videoId",
                    listOf("comment/list"),
                    waitMs = 12_000,
                    clickJs = DouyinSocial.clickCommentJs(),
                    mobileUa = false,
                )
            }.getOrNull()
            if (got != null && DySignPool.ok(got.second)) {
                DySignPool.put("comment/list", got.first, got.third)
                YLog.i("douyin", "评论签名预热完成 ${System.currentTimeMillis() - t0}ms（点评论时零等待）")
            } else {
                YLog.w("douyin", "评论签名预热没截到（${System.currentTimeMillis() - t0}ms），不影响后续")
            }
        } finally {
            DySignPool.gate.unlock()
        }
    }

    override suspend fun comments(
        videoId: String,
        aid: Long,
        cursor: Long,
        size: Int,
    ): CommentPage? = runCatching { DouyinSocial.comments(videoId, cursor, size) }.getOrNull()

    override suspend fun replies(
        videoId: String,
        aid: Long,
        rootId: String,
        cursor: Long,
        size: Int,
    ): CommentPage? = runCatching { DouyinSocial.replies(videoId, rootId, cursor, size) }.getOrNull()

    /**
     * 抖音取流：先查自己记的直链，没有（或要求重签）就重新现签一次 feed。
     * 以前这一整段写在 `VideoController.resolveMvStream` 的 `if (mv.sourceId == "douyin")` 分支里，
     * 连 UA / Referer 头都写在那边——控制器凭什么知道抖音要什么样的 UA。
     */
    override suspend fun stream(videoId: String, cid: Long?, resign: Boolean): MvStream? {
        if (!com.yanchi.music.core.source.SourceToggle.isEnabled(id)) {
            YLog.i("douyin", "抖音在内容源里关掉了，跳过现签")
            return null
        }
        var url = if (resign) null else plays[videoId]
        if (url == null) {
            val raw = runCatching { DouyinWeb.feedJson(20, force = true) }.getOrNull()
            if (raw != null) {
                val r = DouyinFeed.parse(raw)
                r.playUrls.forEach { (k, v) -> plays[k] = v }
                r.items.forEach { item -> item.directUrl?.let { plays[item.id] = it } }
                YLog.i("douyin", "重新现签 ${r.playUrls.size} 条直链")
            } else {
                YLog.w("douyin", "重新现签失败（WebView 没拿到 feed）")
            }
            url = plays[videoId]
        }
        if (url == null) return null
        return MvStream(
            videoUrl = url,
            label = "抖音 H.264",
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                "Referer" to "https://www.douyin.com/",
            ),
        )
    }
}
