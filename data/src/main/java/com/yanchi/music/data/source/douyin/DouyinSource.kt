package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceSpec

/**
 * 抖音（视频推荐流）。
 *
 * 它不是一个能按关键词搜歌的源，所以 [search] 一律空、[resolveStream] 一律 null；
 * 真正的取数在 `HiddenWeb.douyinFeedJson()` 里由页面自己现签，解析在 [DouyinFeed]。
 * 注册成 [MusicSource] 只为一件事：让「内容源」里有它自己的开关行，
 * 开关的 key 一直是 `soda`（视频流那边读的就是 `SourceToggle.isEnabled("soda")`），
 * 以前没有这一行，用户在界面上关不掉它。
 */
class DouyinSource : MusicSource {
    override val id = "soda"
    override val displayName = "抖音"
    override val kinds: Set<MediaKind> = setOf(MediaKind.VIDEO)
    override val spec = SourceSpec(
        id = "soda",
        displayName = "抖音",
        kinds = setOf(MediaKind.VIDEO),
        group = SourceSpec.GROUP_PLATFORM,
        note = "视频推荐流：tab/feed 由隐藏 WebView 在页面内现签（实测 200 / 20 条），不是关键词搜索源；" +
            "汽水音乐的搜索接口要独立签名，未接",
        musicdlClient = "SodaMusicClient",
        probeUrl = "https://www.douyin.com",
        login = true,
    )

    /** 现签一次推荐流，供「内容源」的试一下与视频流共用 */
    suspend fun feed(count: Int = 20): DouyinFeed.Result? {
        val raw = HiddenWeb.douyinFeedJson(count) ?: run {
            YLog.w("douyin", "feed 没拿到（WebView 现签失败 / 未登录 / 风控）")
            return null
        }
        return DouyinFeed.parse(raw)
    }

    /** 视频推荐流没有关键词搜索，别让聚合搜索把它当空结果源反复打 */
    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()

    /** 视频直链由视频流那条链路自己取（`MusicViewModel` 按 `mv.sourceId == "douyin"` 走现签） */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null

    override suspend fun lyric(song: Song): String? = null

    override fun supportedQualities(): List<Quality> = emptyList()
}
