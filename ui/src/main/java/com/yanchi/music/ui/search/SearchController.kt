package com.yanchi.music.ui.search

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.discover.ContentHub
import com.yanchi.music.data.discover.SourceIssue
import com.yanchi.music.data.local.SearchHistory
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.SearchMode
import com.yanchi.music.ui.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 搜索域：一次搜索 + 翻页 + 补时长 + 失败原因归拢。
 *
 * 从 MusicViewModel 搬出来时只改了三处接线：状态读写换成 read()/write()、
 * viewModelScope 换成注入的 scope、「取哪几个源」由 ViewModel 交进来
 * （源的开关与分类判断还留在 ViewModel，这里不重复一份）。
 */
class SearchController(
    private val scope: CoroutineScope,
    private val read: () -> UiState,
    private val write: ((UiState) -> UiState) -> Unit,
    private val sourcesFor: (UiState) -> List<MusicSource>,
    /**
     * 记一次搜索词。默认落 [SearchHistory]（要 Context 初始化），
     * 单独留一个口子是为了让搜索流程能在纯 JVM 里用假源跑通——
     * 搜索本身跟「历史存哪」无关，不该被一个 SharedPreferences 绑住测不了。
     */
    private val rememberSearch: (String) -> Unit = { SearchHistory.add(it) },
) {

    /**
     * 视频 / MV 搜索翻页。
     *
     * 以前这里自己并发问 B 站与抖音、自己 `filter { none { it.id == m.id } }`、
     * 自己算 `hasMore = more.isNotEmpty()`——两个 tab 各抄一份，且「抖音开着、B 站关掉」时
     * 翻页直接停住（续页只问 B 站）。现在页码交给中间层：谁还能给、给到第几页，都是它的事。
     */
    fun loadMoreSearchMv() {
        val st = read()
        val q = st.query.trim()
        if (q.isBlank() || st.loading || st.loadingMore) return
        when (st.searchMode) {
            SearchMode.VIDEO -> {
                if (!st.videoSearchHasMore) return
                write { it.copy(loadingMore = true) }
                scope.launch {
                    val page = st.videoSearchPage + 1
                    val paged = runCatching {
                        ContentHub.videos(SourceSlot.VIDEO, q, page, 18)
                    }.getOrNull()
                    val add = paged?.items.orEmpty()
                    write {
                        it.copy(
                            videoItems = it.videoItems + add,
                            videoSearchPage = page,
                            videoSearchHasMore = paged?.hasMore == true,
                            loadingMore = false,
                        )
                    }
                    YLog.i("search", "视频第 $page 页 +${add.size}（${paged?.answered?.joinToString("/").orEmpty()}）: $q")
                }
            }
            SearchMode.MV -> {
                if (!st.mvSearchHasMore) return
                write { it.copy(loadingMore = true) }
                scope.launch {
                    val page = st.mvSearchPage + 1
                    val paged = runCatching {
                        ContentHub.videos(SourceSlot.MV, q, page, 12)
                    }.getOrNull()
                    val add = paged?.items.orEmpty()
                    write {
                        it.copy(
                            mvItems = it.mvItems + add,
                            mvSearchPage = page,
                            mvSearchHasMore = paged?.hasMore == true,
                            loadingMore = false,
                        )
                    }
                    YLog.i("search", "MV 第 $page 页 +${add.size}（${paged?.answered?.joinToString("/").orEmpty()}）: $q")
                }
            }
            else -> Unit
        }
    }

    fun search() {
        val q = read().query.trim()
        if (q.isBlank()) return
        rememberSearch(q)
        write {
            it.copy(
                loading = true, notice = null, page = 0, hasMore = true, loadingMore = false,
                artists = emptyList(), albums = emptyList(),
            )
        }
        scope.launch {
            // 内容源里被关掉的源不参与搜索。听书模式只让听书站出手，
            // 否则「鬼吹灯」这种词会把一堆同名歌搜出来，结果里全是歌不是书。
            //
            // 合并、去重、主力优先、备用补量、分页状态全部交给 ContentHub：
            // 这里只负责「要第 0 页、多少条」和把结果写进状态。
            val mode = read().searchMode
            val slot = when (mode) {
                SearchMode.AUDIOBOOK -> com.yanchi.music.core.source.SourceSlot.AUDIOBOOK
                SearchMode.RADIO -> com.yanchi.music.core.source.SourceSlot.RADIO
                else -> com.yanchi.music.core.source.SourceSlot.MUSIC
            }
            com.yanchi.music.data.discover.ContentHub.reset()
            val paged = runCatching {
                com.yanchi.music.data.discover.ContentHub.songs(
                    slot = slot,
                    keyword = q,
                    page = 0,
                    size = 20,
                    sources = sourcesFor(read()),
                )
            }.getOrElse { e ->
                YLog.w("search", "hub 搜「$q」整体失败: ${e.message}", e)
                null
            }
            val merged = paged?.items.orEmpty()

            write {
                it.copy(
                    results = merged,
                    loading = false,
                    hasMore = paged?.hasMore ?: false,
                    notice = when {
                        merged.isNotEmpty() -> null
                        // 有源是真失败了就按失败原因说，别退回「没有搜到结果」——
                        // 以前只要还有一个源「成功但 0 条」，整句话就变成没搜到，原因全丢了
                        !paged?.issues.isNullOrEmpty() -> hubFailNotice(paged!!.issues)
                        else -> Notice(NoticeKind.Info, "没有搜到结果")
                    },
                )
            }
            if (merged.isNotEmpty()) fillMissingDurations(merged)

            // 综合页分区：音乐走歌手/专辑卡；听书走听书专辑；电台没有歌手/专辑分区；
            // 视频与 MV 走同一套中间层的视频列表（源在接口上申报能力，界面不认识任何具体源类）
            if (read().searchMode == SearchMode.VIDEO) {
                val paged = runCatching { ContentHub.videos(SourceSlot.VIDEO, q, 0, 18) }.getOrNull()
                val videos = paged?.items.orEmpty()
                write {
                    it.copy(
                        artists = emptyList(), albums = emptyList(), videoItems = videos,
                        videoSearchPage = 0, videoSearchHasMore = paged?.hasMore == true,
                    )
                }
                if (videos.isEmpty()) {
                    write { it.copy(notice = videoEmptyNotice(paged?.issues.orEmpty(), "视频")) }
                } else {
                    YLog.i(
                        "search",
                        "视频: ${videos.size} 条（${paged?.answered?.joinToString("/").orEmpty()}）: $q",
                    )
                }
            } else if (read().searchMode == SearchMode.MV) {
                val paged = runCatching { ContentHub.videos(SourceSlot.MV, q, 0, 12) }.getOrNull()
                val mvs = paged?.items.orEmpty()
                write {
                    it.copy(
                        artists = emptyList(), albums = emptyList(), mvItems = mvs,
                        mvSearchPage = 0, mvSearchHasMore = paged?.hasMore == true,
                    )
                }
                if (mvs.isEmpty()) {
                    write { it.copy(notice = videoEmptyNotice(paged?.issues.orEmpty(), "MV")) }
                } else {
                    YLog.i(
                        "search",
                        "MV: ${mvs.size} 支（${paged?.answered?.joinToString("/").orEmpty()}）: $q",
                    )
                }
            } else if (read().searchMode == SearchMode.RADIO) {
                // 电台卡：中间层统一「按类取源 + 主力优先 + 去重 + 分页」，这里不再自己 flatMap
                val cards = com.yanchi.music.data.discover.ContentHub
                    .albums(MediaKind.RADIO, q, page = 0, size = 12).items
                write { it.copy(artists = emptyList(), albums = cards) }
                YLog.i("search", "电台卡: ${cards.size} 张（${cards.map { it.sourceId }.distinct().joinToString("/")}）: $q")
            } else if (read().searchMode == SearchMode.AUDIOBOOK) {
                // 听书专辑：同一套中间层，喜马拉雅 / 蜻蜓 / 懒人听书谁配了 albums 段谁就上
                val cards = com.yanchi.music.data.discover.ContentHub
                    .albums(MediaKind.AUDIOBOOK, q, page = 0, size = 12).items
                write { it.copy(artists = emptyList(), albums = cards) }
                YLog.i("search", "听书专辑: ${cards.size} 张（${cards.map { it.sourceId }.distinct().joinToString("/")}）: $q")
            } else {
                // 综合分区：音频类源各交歌手卡/专辑卡，视频站交 MV —— 三块都问中间层，
                // 界面不认识任何具体源类，也不再自己 flatMap / 按注册顺序排队
                coroutineScope {
                    val artistsJob = async(Dispatchers.IO) {
                        ContentHub.artists(q, page = 0, size = 6).items
                    }
                    val albumsJob = async(Dispatchers.IO) {
                        ContentHub.albums(MediaKind.AUDIO, q, page = 0, size = 12).items
                    }
                    val mvsJob = async(Dispatchers.IO) {
                        ContentHub.videos(SourceSlot.MV, q, 0, 6).items
                    }
                    val artists = artistsJob.await()
                    val albums = albumsJob.await()
                    val mvs = mvsJob.await()
                    write { it.copy(artists = artists, albums = albums, mvItems = mvs) }
                    YLog.i("search", "分区: 歌手 ${artists.size} / 专辑 ${albums.size} / MV ${mvs.size}: $q")
                }
            }
        }
    }

    /** 搜索结果翻页：页码交给 ContentHub，它记着每个源翻到第几页，不会重拿第一页 */
    fun loadMore() {
        val st = read()
        if (st.loading || st.loadingMore || !st.hasMore) return
        val q = st.query.trim()
        if (q.isBlank()) return
        val next = st.page + 1
        write { it.copy(loadingMore = true) }
        scope.launch {
            val mode = st.searchMode
            val slot = when (mode) {
                SearchMode.AUDIOBOOK -> com.yanchi.music.core.source.SourceSlot.AUDIOBOOK
                SearchMode.RADIO -> com.yanchi.music.core.source.SourceSlot.RADIO
                else -> com.yanchi.music.core.source.SourceSlot.MUSIC
            }
            val paged = runCatching {
                com.yanchi.music.data.discover.ContentHub.songs(
                    slot = slot, keyword = q, page = next, size = 20, sources = sourcesFor(st),
                )
            }.getOrNull()
            val fresh = paged?.items.orEmpty()
            YLog.i(
                "search",
                "翻到第 ${next + 1} 页: +${fresh.size} 条（${paged?.answered?.joinToString("/").orEmpty()}）" +
                    if (paged?.hasMore == false) "（没有更多了）" else "",
            )
            write {
                it.copy(
                    results = it.results + fresh,
                    loadingMore = false,
                    page = next,
                    hasMore = paged?.hasMore ?: false,
                )
            }
            if (fresh.isNotEmpty()) fillMissingDurations(fresh)
        }
    }

    /**
     * 咪咕的列表接口不带时长，只能一首一首查详情。这里丢到后台按 4 条并发补，
     * 补到一条刷一条，列表先出来、时长随后填上，不阻塞搜索。
     */
    private fun fillMissingDurations(list: List<Song>) {
        // 按源配额补：mitu/buguyy 要现解析才能反推时长，全量补会把搜索后的网络占满
        val missing = list.filter { it.durationMs <= 0L }
            .groupBy { it.sourceId }
            .flatMap { (_, songs) -> songs.take(12) }
        if (missing.isEmpty()) return
        scope.launch {
            missing.chunked(4).forEach { chunk ->
                chunk.map { song ->
                    async(Dispatchers.IO) {
                        val source = SourceRegistry.byId(song.sourceId) ?: return@async null
                        val result = runCatching { source.enrichDuration(song) }
                        // 大部分源本来就不补时长（声明式源一律靠播放器回填），返回 null 是常态：
                        // 只有「拿到了」和「真出错」才值得写一行，否则一次搜索就刷十几行 null 把日志淹了
                        if (result.isFailure) {
                            YLog.w("duration", "${song.sourceId}/${song.id} 补时长失败", result.exceptionOrNull())
                        } else if (result.getOrNull() != null) {
                            YLog.i("duration", "${song.sourceId}/${song.id} -> ${result.getOrNull()}")
                        }
                        val ms = result.getOrNull() ?: return@async null
                        Triple(song.sourceId, song.id, ms)
                    }
                }.awaitAll().filterNotNull().forEach { (sourceId, id, ms) ->
                    write { st ->
                        st.copy(
                            results = st.results.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            queue = st.queue.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            current = st.current?.let {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                        )
                    }
                }
            }
        }
    }

    /**
     * 视频 / MV 一栏为空时说什么。
     *
     * 三种情况要分开：视频站全被关掉（去内容源打开）、源是真的失败了（带原因和重试）、
     * 就是没有这个词的视频。以前只剩最后一种，前两种都长得像「关键词有问题」。
     */
    private fun videoEmptyNotice(issues: List<SourceIssue>, noun: String): Notice {
        if (SourceRegistry.enabled(MediaKind.VIDEO).isEmpty()) {
            return Notice(
                NoticeKind.SourceOff,
                "视频站现在都关着 —— 至少打开一个，$noun 搜索才有源",
            )
        }
        if (issues.isNotEmpty()) return hubFailNotice(issues)
        return Notice(NoticeKind.Info, "没有搜到$noun")
    }

    /**
     * 搜索全失败时的提示：按 kind 分组说清「是登录、是风控、还是接口变了」。
     * 以前所有失败都写「网络或接口异常」，403 要登录和 412 风控看起来一模一样。
     */
    private fun searchFailNotice(
        fails: List<Pair<String, com.yanchi.music.core.source.SourceFail>>,
        totalActive: Int = 0,
    ): Notice {
        if (fails.isEmpty()) {
            return Notice(NoticeKind.Network, "所有源都请求失败了（网络或接口异常）")
        }
        val names = SourceRegistry.all().associate { it.id to it.displayName }
        val groups = fails.groupBy { it.second.kind }.toList()
            .sortedByDescending { it.second.size }
        val head = groups.first().first
        // 名字最多列 3 个，剩下的用「等 N 个」—— 26 个源全列出来会把提示条挤爆，
        // 真正要读的是「哪一类失败、有几个」，具体名单留给日志
        val body = groups.take(3).joinToString("；") { (kind, list) ->
            val top = list.take(3).joinToString("、") { names[it.first] ?: it.first }
            val more = if (list.size > 3) " 等 ${list.size} 个" else ""
            "${kind.label} $top$more"
        }
        // 登录类给一句「去哪儿登录」的说明（导航在 UI 层，ViewModel 不越界），
        // 其余给一个真能点的「重试」按钮，点它就是把当前搜索重跑一遍
        val hint = when (head) {
            com.yanchi.music.core.source.FailKind.Login -> "，去「内容源」页登录后重搜"
            com.yanchi.music.core.source.FailKind.Schema -> "，可能是接口改版了"
            else -> ""
        }
        val actionLabel = if (head == com.yanchi.music.core.source.FailKind.Login) null else "重试"
        val onAction: (() -> Unit)? = if (actionLabel == null) null else ({ search() })
        val kind = when (head) {
            com.yanchi.music.core.source.FailKind.Login -> NoticeKind.Login
            com.yanchi.music.core.source.FailKind.Paid -> NoticeKind.Paid
            com.yanchi.music.core.source.FailKind.Schema -> NoticeKind.Schema
            com.yanchi.music.core.source.FailKind.Empty -> NoticeKind.Info
            com.yanchi.music.core.source.FailKind.Network -> NoticeKind.Network
        }
        val who = if (totalActive > 0 && fails.size >= totalActive) "全部 ${fails.size} 个源都没成"
        else "${fails.size} 个源没成（另有源通了但 0 条）"
        return Notice(kind, "$who：$body$hint", actionLabel, onAction)
    }

    /**
     * 中间层给的失败清单 → 一句人话。
     *
     * 和 [searchFailNotice] 的区别不是写法，是来源：那边要 `SourceFail` 异常对象，
     * 这边只要 `ContentHub` 收敛过的 `SourceIssue`（源 id + 名字 + 分类 + 原文），
     * 界面这一侧再也不用 catch 各源的异常类型。
     */
    private fun hubFailNotice(issues: List<com.yanchi.music.data.discover.SourceIssue>): Notice {
        if (issues.isEmpty()) return Notice(NoticeKind.Network, "所有源都请求失败了（网络或接口异常）")
        val groups = issues.groupBy { it.label }.toList().sortedByDescending { it.second.size }
        val body = groups.take(3).joinToString("；") { (label, list) ->
            val top = list.take(3).joinToString("、") { it.displayName }
            val more = if (list.size > 3) " 等 ${list.size} 个" else ""
            "$label $top$more"
        }
        val first = groups.first().second.first()
        val kind = when (first.label) {
            com.yanchi.music.core.source.FailKind.Login.label -> NoticeKind.Login
            com.yanchi.music.core.source.FailKind.Paid.label -> NoticeKind.Paid
            com.yanchi.music.core.source.FailKind.Schema.label -> NoticeKind.Schema
            com.yanchi.music.core.source.FailKind.Empty.label -> NoticeKind.Info
            else -> NoticeKind.Network
        }
        val hint = when (kind) {
            NoticeKind.Login -> "，去「内容源」页登录后重搜"
            NoticeKind.Schema -> "，可能是接口改版了"
            else -> ""
        }
        val label = if (kind == NoticeKind.Login) null else "重试"
        return Notice(
            kind,
            "${issues.size} 个源没成：$body$hint",
            label,
            if (label == null) null else ({ search() }),
        )
    }
}
