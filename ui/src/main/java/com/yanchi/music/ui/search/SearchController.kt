package com.yanchi.music.ui.search

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.local.SearchHistory
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.bilibili.BilibiliSource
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
    private val bili: () -> BilibiliSource?,
) {

    /**
     * 视频 / MV 搜索翻页。以前这两个 tab 根本没有翻页 —— 结果页是个固定列表，
     * 用户滚到底就只能看到第一页，看着像"加载不出来"。
     *
     * 抖音开着时也会并一页进来（`DouyinSocial.searchVideos`），失败就只出 B 站那一份，
     * 不把整页结果弄成空。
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
                    val bili = bili()
                    val more = if (bili != null) {
                        runCatching { bili.searchMvs(q, page, 18, appendMvSuffix = false) }
                            .getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val dy = runCatching {
                        com.yanchi.music.data.source.douyin.DouyinSocial.searchVideos(q, 1, 12)
                    }.getOrDefault(emptyList())
                    val add = (more + dy).filter { m -> read().videoItems.none { it.id == m.id } }
                    write {
                        it.copy(
                            videoItems = it.videoItems + add,
                            videoSearchPage = page,
                            videoSearchHasMore = more.isNotEmpty() || dy.isNotEmpty(),
                            loadingMore = false,
                        )
                    }
                    YLog.i("search", "视频第 $page 页 +${add.size}（B站 ${more.size} / 抖音 ${dy.size}）: $q")
                }
            }
            SearchMode.MV -> {
                if (!st.mvSearchHasMore) return
                write { it.copy(loadingMore = true) }
                scope.launch {
                    val page = st.mvSearchPage + 1
                    val bili = bili()
                    val more = if (bili != null) {
                        runCatching { bili.searchMvs(q, page, 12) }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val dy = runCatching {
                        com.yanchi.music.data.source.douyin.DouyinSocial.searchVideos(q, 1, 12)
                    }.getOrDefault(emptyList())
                    val add = (more + dy).filter { m -> read().mvItems.none { it.id == m.id } }
                    write {
                        it.copy(
                            mvItems = it.mvItems + add,
                            mvSearchPage = page,
                            mvSearchHasMore = more.isNotEmpty() || dy.isNotEmpty(),
                            loadingMore = false,
                        )
                    }
                    YLog.i("search", "MV 第 $page 页 +${add.size}（B站 ${more.size} / 抖音 ${dy.size}）: $q")
                }
            }
            else -> Unit
        }
    }

    fun search() {
        val q = read().query.trim()
        if (q.isBlank()) return
        SearchHistory.add(q)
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

            // 综合页分区：音乐走网易云歌手/专辑；听书走喜马拉雅专辑；电台没有歌手/专辑分区
            if (read().searchMode == SearchMode.VIDEO) {
                // B 站被关掉就当作没有这个源，别让 MV 列表假装空
                val bili = bili()
                // 这里原来是 runCatching{}.getOrDefault(emptyList())，异常被吞成 0 条，
                // 界面上只剩一句「没有搜到视频」——412 风控和接口改版长得一模一样。现在把原因记出来。
                // 两个源并发：B 站是快的那个，抖音要开页面现签（十几秒），串行会让整页等太久
                val dyOn = com.yanchi.music.core.source.SourceToggle.isEnabled("soda")
                val dyDefer = async(Dispatchers.IO) {
                    if (!dyOn) emptyList()
                    else runCatching {
                        com.yanchi.music.data.source.douyin.DouyinSocial.searchVideos(q, 1, 12)
                    }.getOrDefault(emptyList())
                }
                val vres = if (bili != null) {
                    runCatching { bili.searchMvs(q, 18, appendMvSuffix = false) }
                } else {
                    Result.failure(IllegalStateException("B 站源被关掉或不可用"))
                }
                val biliVideos = vres.getOrDefault(emptyList())
                val dyVideos = dyDefer.await()
                // 去重后并起来：B 站打头，抖音跟在后面
                val videos = (biliVideos + dyVideos).distinctBy { it.id }
                val vfail = vres.exceptionOrNull()
                // 视频结果以前是死列表：只拉一页、也没有"还有没有下一页"，
                // 所以 B 站开着时滚到底也翻不动。这里把游标和 hasMore 记上。
                write {
                    it.copy(
                        artists = emptyList(), albums = emptyList(), videoItems = videos,
                        // 「还有没有下一页」只看 B 站那一份：抖音搜索不复用签名，每次都要开页，
                        // 翻页只能靠 B 站顶，不然每滚一下都要等十几秒
                        videoSearchPage = 1, videoSearchHasMore = biliVideos.size >= 18,
                    )
                }
                if (vfail != null && bili == null && dyVideos.isEmpty()) {
                    // 空列表本身没有信息量：用户看到的是「没有搜到视频」，会以为关键词有问题，
                    // 其实是这条线只有 B 站一个源，而它在内容源里被关掉了。
                    write {
                        it.copy(
                            notice = Notice(
                                NoticeKind.SourceOff,
                                "B 站和抖音现在都关着 —— 至少打开一个，视频搜索才有源",
                            ),
                        )
                    }
                }
                if (vfail == null) {
                    YLog.i("search", "视频: ${videos.size} 条（B站 ${biliVideos.size} / 抖音 ${dyVideos.size}）: $q")
                } else {
                    val f = com.yanchi.music.core.source.Fails.of(vfail)
                    YLog.w(
                        "search",
                        "视频失败[${f.kind.label}]: $q · ${f.detail}",
                        if (f.isFromSource) null else vfail,
                    )
                }
            } else if (read().searchMode == SearchMode.MV) {
                // B 站被关掉就当作没有这个源，别让 MV 列表假装空
                val bili = bili()
                val dyOnMv = com.yanchi.music.core.source.SourceToggle.isEnabled("soda")
                val dyDeferMv = async(Dispatchers.IO) {
                    if (!dyOnMv) emptyList()
                    else runCatching {
                        com.yanchi.music.data.source.douyin.DouyinSocial.searchVideos(q, 1, 12)
                    }.getOrDefault(emptyList())
                }
                val mres = if (bili != null) {
                    runCatching { bili.searchMvs(q, 12) }
                } else {
                    Result.failure(IllegalStateException("B 站源被关掉或不可用"))
                }
                val biliMvs = mres.getOrDefault(emptyList())
                val dyMvs = dyDeferMv.await()
                val mvs = (biliMvs + dyMvs).distinctBy { it.id }
                val mfail = mres.exceptionOrNull()
                write {
                    it.copy(
                        artists = emptyList(), albums = emptyList(), mvItems = mvs,
                        mvSearchPage = 1, mvSearchHasMore = biliMvs.size >= 12,
                    )
                }
                if (mfail != null && bili == null && dyMvs.isEmpty()) {
                    write {
                        it.copy(
                            notice = Notice(
                                NoticeKind.SourceOff,
                                "B 站和抖音现在都关着 —— 至少打开一个，MV 搜索才有源",
                            ),
                        )
                    }
                }
                if (mfail == null) {
                    YLog.i("search", "MV: ${mvs.size} 支（B站 ${biliMvs.size} / 抖音 ${dyMvs.size}）: $q")
                } else {
                    val f = com.yanchi.music.core.source.Fails.of(mfail)
                    YLog.w(
                        "search",
                        "MV 失败[${f.kind.label}]: $q · ${f.detail}",
                        if (f.isFromSource) null else mfail,
                    )
                }
            } else if (read().searchMode == SearchMode.RADIO) {
                // 电台卡：CardHub 统一「按类取源 + 并发问 + 轮转混合」，这里不再自己 flatMap
                val cards = com.yanchi.music.data.discover.ContentHub
                    .albums(MediaKind.RADIO, q, page = 0, size = 12).items
                write { it.copy(artists = emptyList(), albums = cards) }
                YLog.i("search", "电台卡: ${cards.size} 张（${cards.map { it.sourceId }.distinct().joinToString("/")}）: $q")
            } else if (read().searchMode == SearchMode.AUDIOBOOK) {
                // 听书专辑：同样交给 CardHub，喜马拉雅 / 蜻蜓 / 懒人听书谁配了 albums 段谁就上
                val cards = com.yanchi.music.data.discover.ContentHub
                    .albums(MediaKind.AUDIOBOOK, q, page = 0, size = 12).items
                write { it.copy(artists = emptyList(), albums = cards) }
                YLog.i("search", "听书专辑: ${cards.size} 张（${cards.map { it.sourceId }.distinct().joinToString("/")}）: $q")
            } else {
                // 综合分区：音频类源各自交歌手卡/专辑卡，视频类源交 MV，全部按开关过滤
                coroutineScope {
                    // 歌手卡与专辑卡各问一次，走同一个 CardHub：同类源、同样轮转、同样去重
                    // 分区卡也走中间层：同一套「主力优先 + 备用补量 + 去重 + 分页」，
                    // 界面不再按源轮转、也不再自己 flatMap
                    val artistsJob = async(Dispatchers.IO) {
                        com.yanchi.music.data.discover.ContentHub.artists(q, page = 0, size = 6).items
                    }
                    val albumsJob = async(Dispatchers.IO) {
                        com.yanchi.music.data.discover.ContentHub.albums(MediaKind.AUDIO, q, page = 0, size = 12).items
                    }
                    val artists = artistsJob.await()
                    val albums = albumsJob.await()
                    val bili = bili()
                    val mvs = if (bili != null) {
                        runCatching { bili.searchMvs(q, 6) }.getOrDefault(emptyList())
                    } else emptyList()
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
