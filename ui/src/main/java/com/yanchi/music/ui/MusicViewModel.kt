package com.yanchi.music.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.discover.Recommend
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.data.source.netease.NeteaseSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 应用级状态容器 + 页面编排。
 *
 * 三个域已经各自独立成 Controller，这里只剩：状态骨架、调试/发现页编排、
 * 内容源开关口径、以及给三个 Controller 的薄转发。
 *  - 播放域：ui/player/PlaybackController.kt（队列 / 取流 / ticker / 歌词 / 音质）
 *  - 视频域：ui/video/VideoController.kt（MV / 视频流 / 评论弹幕 / 续播）
 *  - 搜索域：ui/search/SearchController.kt（搜索 / 分页 / 补时长）
 */
class MusicViewModel(app: Application) : AndroidViewModel(app) {
    /**
     * 源列表直接从注册表读，装配在 `MusicApp.onCreate` 里做一次
     * （`data/source/SourceList`）。这里不再列一遍，加源不用改 ViewModel。
     */
    internal val sources: List<MusicSource> get() = SourceRegistry.all()

    // ==== 状态骨架：一份聚合快照 + 五片域流 ====

    private val lock = Any()

    /** 唯一的聚合快照：读的人拿它，写的人拿它做基准，避免各域基于两份旧值互相覆盖 */
    @Volatile
    private var snap: UiState = UiState(favorites = Favorites.all())

    /**
     * 五个域各一条流。谁写哪一片，谁就让那一片的订阅者醒来；
     * 对外仍然只暴露一个 `state: StateFlow<UiState>`，UI 侧 0 改动。
     */
    private val playerFlow = MutableStateFlow(snap.playerUi())
    private val searchFlow = MutableStateFlow(snap.searchUi())
    private val videoFlow = MutableStateFlow(snap.videoUi())
    private val discoverFlow = MutableStateFlow(snap.discoverUi())
    private val shellFlow = MutableStateFlow(snap.shellUi())

    val state: StateFlow<UiState> =
        combine(playerFlow, searchFlow, videoFlow, discoverFlow, shellFlow) { _, _, _, _, _ -> snap }
            .stateIn(viewModelScope, SharingStarted.Eagerly, snap)

    /** 同步读当前快照：ticker 与 Controller 写后立刻读，必须看到刚写进去的值 */
    internal fun snapshot(): UiState = snap

    internal fun update(block: (UiState) -> UiState) {
        synchronized(lock) {
            val next = block(snap)
            if (next === snap) return
            snap = next
            val p = next.playerUi()
            if (p != playerFlow.value) playerFlow.value = p
            val s = next.searchUi()
            if (s != searchFlow.value) searchFlow.value = s
            val v = next.videoUi()
            if (v != videoFlow.value) videoFlow.value = v
            val d = next.discoverUi()
            if (d != discoverFlow.value) discoverFlow.value = d
            val sh = next.shellUi()
            if (sh != shellFlow.value) shellFlow.value = sh
        }
    }

    // ==== 播放域：实现在 ui/player/PlaybackController.kt，这里只留薄转发 ====

    internal val play = com.yanchi.music.ui.player.PlaybackController(
        scope = viewModelScope,
        read = { snapshot() },
        write = { update(it) },
        app = { getApplication() },
        activeSources = { activeSources(it) },
    ).also { p ->
        // 「懒人听书点书 = 进目录页」这件事属于搜索/详情域，播放域只回调出去
        p.bindOpenBook { song -> openAlbum(song.id, song.sourceId) }
    }

    fun play(song: Song) = play.play(song)
    fun playFrom(list: List<Song>, song: Song, title: String? = null, cover: String? = null) =
        play.playFrom(list, song, title, cover)
    fun playAll(list: List<Song>, title: String? = null, cover: String? = null) =
        play.playAll(list, title, cover)
    fun shuffleAll(list: List<Song>, title: String? = null, cover: String? = null) =
        play.shuffleAll(list, title, cover)
    fun setQueueMeta(title: String?, cover: String?) = play.setQueueMeta(title, cover)
    fun playLiveRadio(radioId: String, name: String, cover: String?) = play.playLiveRadio(radioId, name, cover)
    fun enqueueNext(song: Song) = play.enqueueNext(song)
    fun playLocalAt(index: Int) = play.playLocalAt(index)
    fun playLocalUri(uri: Uri) = play.playLocalUri(uri)
    fun playInQueue(index: Int) = play.playInQueue(index)
    fun playMode(mode: String) = play.playMode(mode)
    fun next() = play.next()
    fun prev() = play.prev()
    fun ensureHotQueue() = play.ensureHotQueue()
    fun retryHotQueue() = play.retryHotQueue()
    fun setQuality(q: Quality) = play.setQuality(q)
    fun cycleRepeatMode() = play.cycleRepeatMode()
    fun togglePlay() = play.togglePlay()
    fun seekTo(fraction: Float) = play.seekTo(fraction)
    fun expandPlayer(expanded: Boolean) = play.expandPlayer(expanded)

    // ==== 视频域：实现在 ui/video/VideoController.kt，这里只留薄转发 ====

    internal val video = com.yanchi.music.ui.video.VideoController(
        scope = viewModelScope,
        read = { snapshot() },
        write = { update(it) },
        pausePlayer = { play.pause() },
        bili = { biliSource() },
        prefs = getApplication<Application>().getSharedPreferences("video_pos", android.content.Context.MODE_PRIVATE),
        ctx = { getApplication() },
    )

    fun openMv(mv: MvItem, resign: Boolean = false, startMs: Long = 0L, cid: Long? = null, page: Int = 1) =
        video.openMv(mv, resign, startMs, cid, page)

    /**
     * 调试直达：按 bvid 直接开 MV 播放页（`--es yanting_mv BV1xx…`）。
     *
     * 为什么需要：视频流是上下滑的推荐池，顺序和热门榜不一致，想验一条特定视频的弹幕/图片弹幕
     * 得滑十几屏。先查 videoFeed 前几页（热门/推荐流本来就在池子里），查不到再走 `view` 直取元数据。
     * 拿不到就如实打印失败，不编一条假条目出来。
     */
    fun openMvByBvid(bvid: String, atMs: Long = 24_000L) {
        val want = bvid.trim()
        if (!want.startsWith("BV")) return
        viewModelScope.launch {
            val src = biliSource()
            if (src == null) {
                com.yanchi.music.core.log.YLog.w("mv", "直达 $want 失败：B 站源没开")
                return@launch
            }
            for (p in 0..2) {
                val hit = runCatching { src.videoFeed(p) }.getOrNull()
                    ?.firstOrNull { it.id == want }
                if (hit != null) {
                    com.yanchi.music.core.log.YLog.i("mv", "直达 $want：在 videoFeed($p) 命中 -> ${hit.title}")
                    openMv(hit, startMs = atMs)
                    return@launch
                }
            }
            val meta = runCatching { src.mvMeta(want) }.getOrNull()
            if (meta == null) {
                com.yanchi.music.core.log.YLog.w("mv", "直达 $want 失败：videoFeed 没有、view 也没拿到元数据")
                return@launch
            }
            com.yanchi.music.core.log.YLog.i("mv", "直达 $want：view 直取 -> ${meta.title}")
            openMv(meta, startMs = atMs)
        }
    }

    fun requestVideoStream(mv: MvItem) = video.requestVideoStream(mv)
    fun nextMv(current: MvItem) = video.nextMv(current)
    fun loadVideoSocial(mv: MvItem, cid: Long) = video.loadVideoSocial(mv, cid)
    fun openComments() = video.openComments()
    fun closeComments() = video.closeComments()
    fun loadMoreComments() = video.loadMoreComments()
    fun loadReplies(c: com.yanchi.music.data.model.VideoComment) = video.loadReplies(c)
    fun collapseReplies(c: com.yanchi.music.data.model.VideoComment) = video.collapseReplies(c)
    fun failoverVideoStream(mv: MvItem): Boolean = video.failoverVideoStream(mv)
    fun pickMvNode(url: String) = video.pickMvNode(url)
    fun failoverMvPlayback(): Boolean = video.failoverMvPlayback()
    fun markVideoStreamDead(mv: MvItem) = video.markVideoStreamDead(mv)
    fun retryVideoStream(mv: MvItem) = video.retryVideoStream(mv)
    fun switchMvQuality(v: com.yanchi.music.data.model.MvVariant) = video.switchMvQuality(v)
    fun revertMvQuality() = video.revertMvQuality()
    fun videoPosOf(id: String): Long = video.videoPosOf(id)
    fun saveVideoPos(id: String, ms: Long) = video.saveVideoPos(id, ms)
    fun videoPageIndex(): Int = video.videoPageIndex()
    fun saveVideoPageIndex(i: Int) = video.saveVideoPageIndex(i)
    fun loadVideo(refresh: Boolean = false) = video.loadVideo(refresh)
    fun loadMoreVideo() = video.loadMoreVideo()
    fun closeMv() = video.closeMv()

    // ==== 搜索域：实现在 ui/search/SearchController.kt，这里只留薄转发 ====

    internal val searchCtl = com.yanchi.music.ui.search.SearchController(
        scope = viewModelScope,
        read = { snapshot() },
        write = { update(it) },
        sourcesFor = { activeSources(it) },
        bili = { biliSource() },
    )

    fun search() = searchCtl.search()

    /** 视频 / MV 搜索结果翻页（以前这两个 tab 是死列表） */
    fun loadMoreSearchMv() = searchCtl.loadMoreSearchMv()
    fun loadMore() = searchCtl.loadMore()

    // ==== 页面编排（发现页 / 专辑 / 音乐人 / 本地库）====

    /** 从发现页点进某个专辑/电台前，先把它的类型记下来，播放历史按类型分栏 */
    fun markQueueKind(kind: String) {
        if (kind.isBlank()) return
        update { it.copy(queueKind = com.yanchi.music.data.source.mediaKindOf(kind)) }
    }

    /** 点专辑进专辑页：不重新走搜索，直接按源拿专辑曲目 */
    fun openAlbum(albumId: String, sourceId: String) {
        if (!com.yanchi.music.core.source.SourceToggle.isEnabled(sourceId)) {
            update {
                it.copy(
                    notice = Notice(
                        NoticeKind.SourceOff,
                        "「${com.yanchi.music.ui.sourceLabel(sourceId)}」在内容源里被关掉了，先打开它再进这张专辑",
                        "去内容源",
                        onAction = {},
                    ),
                )
            }
            return
        }
        update { it.copy(albumLoading = true, albumDetail = null) }
        viewModelScope.launch {
            YLog.i("album", "打开专辑 $albumId ($sourceId)")
            // 详情交给源自己：专辑 / 主播 / 频道 / 听书各家的形状不一样，但入口是同一个方法。
            // 以前这里是一串 `when (sourceId)`，每接一种内容就要回来改一次界面。
            val detail = com.yanchi.music.data.source.SourceRegistry.byId(sourceId)?.albumDetail(albumId)
            update {
                it.copy(
                    albumLoading = false,
                    albumDetail = detail,
                    notice = if (detail == null) {
                        Notice(NoticeKind.Schema, "这张专辑没取到，接口没给数据")
                    } else null,
                )
            }
            if (detail != null) YLog.i("album", "专辑 ${detail.name}: ${detail.songs.size} 首 / 共 ${detail.totalCount}")
        }
    }

    fun closeAlbum() {
        update { it.copy(albumDetail = null, albumLoading = false) }
    }

    fun setQuery(q: String) = update { it.copy(query = q) }

    /**
     * 每次打开搜索页先复位：上一轮的结果、模式、分页都不能留到下一次。
     * 之前是「打开就还是上次那批结果」，容易让人以为搜过了。
     */
    fun resetSearch() {
        update {
            it.copy(
                query = "", results = emptyList(), artists = emptyList(), albums = emptyList(),
                notice = null, loading = false, loadingMore = false, page = 0, hasMore = true,
                searchMode = SearchMode.SONG,
                mvItems = emptyList(), videoItems = emptyList(), resolvingId = null,
            )
        }
    }

    /** 心形按钮：本机收藏，立即反映到列表 */
    fun toggleFavorite(song: Song): Boolean {
        val now = Favorites.toggle(song)
        update { it.copy(favorites = Favorites.all()) }
        YLog.i("favorite", "${if (now) "收藏" else "取消收藏"} ${song.title} (${song.sourceId}/${song.id})")
        return now
    }

    /**
     * 唯一入口：切搜索范围。
     *
     * 以前是四个独立布尔，每处 copy 都要手动把另外三个清 false；漏一处就变成
     * 「听书和电台同时生效」。现在枚举只有一支，互斥不需要维护。
     */
    fun setSearchMode(mode: SearchMode) {
        if (snapshot().searchMode == mode) return
        update { it.copy(searchMode = mode) }
        if (snapshot().query.isNotBlank()) search()
    }

    /** 听书 tab：只切搜索范围，不换页面 */
    fun setBookMode(on: Boolean) = setSearchMode(if (on) SearchMode.AUDIOBOOK else SearchMode.SONG)

    /** 电台 tab：只让电台站出手 */
    fun setRadioMode(on: Boolean) = setSearchMode(if (on) SearchMode.RADIO else SearchMode.SONG)

    /** 搜索页「视频」：同一条 B 站搜索线，只是关键词不补 "MV"，出来的是普通视频 */
    fun setVideoMode(on: Boolean) = setSearchMode(if (on) SearchMode.VIDEO else SearchMode.SONG)

    /** MV 分类：只让 B 站 MV 站出来 */
    fun setMvMode(on: Boolean) = setSearchMode(if (on) SearchMode.MV else SearchMode.SONG)

    fun toggleDanmaku() = update { it.copy(danmakuOn = !it.danmakuOn) }
    fun setDanmakuOpacity(v: Float) = update { it.copy(danmakuOpacity = v.coerceIn(0.2f, 1f)) }
    fun setDanmakuArea(v: Float) = update { it.copy(danmakuArea = v) }
    fun setDanmakuSize(v: Int) = update { it.copy(danmakuSize = v) }
    fun setDanmakuSpeed(v: Int) = update { it.copy(danmakuSpeed = v) }

    fun setEndAction(next: Boolean = false, repeat: Boolean = false, pause: Boolean = false) = update {
        it.copy(mvAutoNext = next, mvRepeat = repeat, mvPauseAtEnd = pause)
    }

    fun setVideoTimer(min: Int) = update { it.copy(mvTimerMin = min) }
    fun toggleBgAudio() = update { it.copy(mvBgAudio = !it.mvBgAudio) }
    fun setAutoRotate(on: Boolean) = update { it.copy(mvAutoRotate = on) }

    fun setDiscoverTab(tab: DiscoverTab) {
        val st = snapshot()
        if (st.discoverLoading || st.discoverRefreshing) return
        if (st.discoverTab == tab && st.discoverLoadedFor == tab) return
        if (tab == DiscoverTab.RECOMMEND) {
            update { it.copy(discoverTab = tab, discoverLoadedFor = tab) }
        } else {
            update { it.copy(discoverTab = tab, discoverHasMore = true) }
            loadDiscover(false)
        }
    }

    fun setMvCategory(cat: String) {
        if (snapshot().discoverMvCat == cat) return
        update {
            it.copy(discoverMvCat = cat, discoverMv = emptyList(), discoverLoading = true, discoverHasMore = true)
        }
        viewModelScope.launch {
            val src = biliSource()
            val list = when {
                src == null -> emptyList()
                cat == "推荐" -> runCatching { src.mvFeed(0, 20) }.getOrDefault(emptyList())
                else -> runCatching { src.searchMvs(cat, 0, 20, true) }.getOrDefault(emptyList())
            }
            update { it.copy(discoverMv = list, discoverLoading = false, discoverHasMore = list.isNotEmpty()) }
        }
    }

    fun setBookCategory(catId: String) {
        if (snapshot().discoverBookCat == catId) return
        update { it.copy(discoverBookCat = catId, discoverBookModules = emptyList(), discoverLoading = true) }
        viewModelScope.launch {
            val qt: com.yanchi.music.data.source.qingting.QingtingDiscover? =
                com.yanchi.music.data.source.qingting.QingtingDiscover
            val modules = if (qt == null) emptyList() else runCatching {
                if (catId == "hot") listOf("热销榜" to qt.hotBooks()) else qt.categoryContent(catId)
            }.getOrDefault(emptyList())
            update { it.copy(discoverBookModules = modules, discoverLoading = false) }
        }
    }

    fun setRadioRegion(regionId: String) {
        if (snapshot().discoverRadioRegion == regionId) return
        update { it.copy(discoverRadios = emptyList(), discoverRadioRegion = regionId, discoverLoading = true) }
        viewModelScope.launch {
            val qt: com.yanchi.music.data.source.qingting.QingtingDiscover? =
                com.yanchi.music.data.source.qingting.QingtingDiscover
            val list = if (qt == null) emptyList() else runCatching { qt.radioByRegion(regionId) }.getOrDefault(emptyList())
            update { it.copy(discoverRadios = list, discoverLoading = false) }
        }
    }

    /** 发现页三个分类各自的首屏：MV / 听书 / 电台；RECOMMEND 还是原来的推荐流 */
    private companion object {
        /** 蜻蜓：唯一提供「分类书架 / 按地区电台架」的源，首屏结构跟别的源不一样 */
        const val QINGTING = "qingting"
    }

    fun loadDiscover(refresh: Boolean) {
        val st = snapshot()
        update { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh) }
        viewModelScope.launch {
            when (st.discoverTab) {
                DiscoverTab.MV -> {
                    val src = biliSource()
                    val list = when {
                        src == null -> emptyList()
                        st.discoverMvCat == "推荐" -> runCatching { src.mvFeed(0, 20) }.getOrDefault(emptyList())
                        else -> runCatching { src.searchMvs(st.discoverMvCat, 0, 20, true) }.getOrDefault(emptyList())
                    }
                    update {
                        it.copy(
                            discoverMv = list,
                            discoverMvPage = 0,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                            discoverHasMore = list.isNotEmpty(),
                        )
                    }
                }
                DiscoverTab.BOOK -> {
                    // 听书主力源决定这一屏是谁：蜻蜓提供分类维度的书架，别的源只有卡片流。
                    // 以前这里无条件问蜻蜓——用户把主力换成喜马拉雅，这一屏还是蜻蜓的内容。
                    val primary = SourceRegistry.primary(SourceSlot.AUDIOBOOK)
                    val cards = if (primary != null && primary.id != QINGTING) {
                        runCatching {
                            com.yanchi.music.data.discover.CardHub.feed(
                                MediaKind.AUDIOBOOK, 0, size = 24,
                                sources = SourceRegistry.primaryFirst(
                                    SourceSlot.AUDIOBOOK,
                                    SourceRegistry.enabled(MediaKind.AUDIOBOOK),
                                ),
                            )
                        }.getOrDefault(emptyList())
                    } else emptyList()
                    val qt: com.yanchi.music.data.source.qingting.QingtingDiscover? =
                        if (primary == null || primary.id == QINGTING) com.yanchi.music.data.source.qingting.QingtingDiscover else null
                    val modules = when {
                        primary != null && primary.id != QINGTING ->
                            if (cards.isEmpty()) emptyList() else listOf((primary.displayName + " · 热门听书") to cards)
                        qt == null -> emptyList()
                        else -> runCatching {
                            if (st.discoverBookCat == "hot") listOf("热销榜" to qt.hotBooks()) else qt.categoryContent(st.discoverBookCat)
                        }.getOrDefault(emptyList())
                    }
                    update {
                        it.copy(
                            discoverBookModules = modules,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                            discoverHasMore = false,
                        )
                    }
                }
                DiscoverTab.RADIO -> {
                    // 电台主力源决定首屏：蜻蜓给「按地区」的电台架，别的源只能给卡片流
                    val primary = SourceRegistry.primary(SourceSlot.RADIO)
                    val qt: com.yanchi.music.data.source.qingting.QingtingDiscover? =
                        if (primary == null || primary.id == QINGTING) com.yanchi.music.data.source.qingting.QingtingDiscover else null
                    // 主播流不再写死荔枝：谁在这一类里、并且能「换一批」，就各自交自己的。
                    // 混合与去重交给 CardHub（和搜索页的卡同一套），这里只关心「这一屏要几张」
                    val radios = if (qt == null) emptyList() else runCatching { qt.radioByRegion(st.discoverRadioRegion) }.getOrDefault(emptyList())
                    val regions = if (qt == null) emptyList() else runCatching { qt.radioRegions() }.getOrDefault(emptyList())
                    val hosts = com.yanchi.music.data.discover.CardHub.feed(
                        MediaKind.RADIO, 0, size = 24,
                        sources = SourceRegistry.primaryFirst(SourceSlot.RADIO, SourceRegistry.enabled(MediaKind.RADIO)),
                    )
                    update {
                        it.copy(
                            discoverRadios = radios,
                            discoverRadioRegions = regions,
                            discoverHosts = hosts,
                            discoverHostPage = 0,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                        )
                    }
                }
                DiscoverTab.RECOMMEND -> {
                    val rec = runCatching { Recommend.load(20) }.getOrDefault(emptyList())
                    update { it.copy(results = if (rec.isNotEmpty()) rec else it.results, discoverLoading = false, discoverRefreshing = false, discoverLoadedFor = st.discoverTab) }
                }
            }
        }
    }

    fun loadMoreDiscover() {
        val s = snapshot()
        if (s.discoverLoading || s.discoverRefreshing || !s.discoverHasMore) return
        when (s.discoverTab) {
            DiscoverTab.MV, DiscoverTab.BOOK, DiscoverTab.RADIO -> update { it.copy(discoverLoading = false) }
            DiscoverTab.RECOMMEND -> {
                update { it.copy(discoverLoading = true) }
                viewModelScope.launch {
                    update { it.copy(discoverLoading = false) }
                }
            }
        }
    }

    /**
     * 按分类取源，且一律过一遍「内容源」里的开关。
     * 以前这里写死成 ximalaya / lizhi / 其余两两排除，开关只管歌曲源，听书电台源关了照样被用。
     */
    /**
     * B10 解析器回归：让当前开着的歌曲源各搜一次（真实请求，不用假响应），
     * 结果落 `getExternalFilesDir/regress/latest.json`，宿主脚本 `tools/regress_sources.sh` 读它做断言。
     */
    fun runSourceRegress(query: String = "jay") {
        viewModelScope.launch {
            val list = SourceRegistry.enabledSongSources()
            YLog.i("regress", "开始回归：$query，${list.size} 个源")
            com.yanchi.music.ui.regress.SourceRegress.run(getApplication(), query, list)
        }
    }

    /**
     * 参与搜索/解析的源。**主力源排第一**，其余保持原序。
     *
     * 以前这里只按类取，顺序就是注册顺序，等于「谁先注册谁优先」——用户要的「每类指定一个主力源」
     * 必须在搜索与取流这一步就生效，否则列表里排后面的源永远轮不到。
     */
    internal fun activeSources(state: UiState): List<MusicSource> = when (state.searchMode) {
        SearchMode.AUDIOBOOK ->
            SourceRegistry.primaryFirst(SourceSlot.AUDIOBOOK, SourceRegistry.enabled(MediaKind.AUDIOBOOK))
        SearchMode.RADIO ->
            SourceRegistry.primaryFirst(SourceSlot.RADIO, SourceRegistry.enabled(MediaKind.RADIO))
        // MV / VIDEO 仍然走「全部歌曲源」：B 站只是综合页多出一栏，搜歌范围不该因此缩水
        else -> SourceRegistry.primaryFirst(SourceSlot.MUSIC, SourceRegistry.enabledSongSources())
    }

    /**
     * 按分类取某个具体实现（听书分类 / 电台地区这些接口目前只有一家实现了）。
     * 仍然先过一遍「这一类里谁被开着」：源被关掉就当它不存在，别偷偷发请求。
     */
    private inline fun <reified T : MusicSource> enabledOf(kind: MediaKind): T? =
        SourceRegistry.enabled(kind).firstOrNull { it is T } as? T

    /**
     * 视频 / MV 源。
     *
     * 权限链：MV 槽位指定的源 → 视频槽位指定的源 → 视频类里第一个 B 站实现。
     * 现在只有 B 站实现了「MV feed / 按分类搜 MV / 分P」这套，所以两个槽位实际上都只能选 B 站；
     * 但取源方式已经是「按用户指定」，以后抖音把 mvFeed 补齐就能直接顶上，不用再改这里。
     */
    internal fun biliSource(): BilibiliSource? {
        (SourceRegistry.primary(SourceSlot.MV) as? BilibiliSource)?.let { return it }
        (SourceRegistry.primary(SourceSlot.VIDEO) as? BilibiliSource)?.let { return it }
        return SourceRegistry.enabled(MediaKind.VIDEO).firstOrNull { it is BilibiliSource } as? BilibiliSource
    }

    /**
     * 音乐人页：点搜索结果里的歌手卡进来。
     *
     * 这里**不再点名网易云**：按音乐源优先级挨个问（主力源第一，其余按 priority），
     * 谁先给得出完整数据就用谁。原因是两家的门槛天差地别——网易云那套要登录才过风控
     * （未登录回 -462），而声明式源（酷狗等）免登录就能给；写死网易云等于关掉它这一页就废。
     */
    fun openArtist(artistId: String) {
        update { it.copy(artistLoading = true) }
        viewModelScope.launch {
            val order = SourceRegistry.primaryFirst(SourceSlot.MUSIC, SourceRegistry.enabledMusicSites())
            var detail: com.yanchi.music.data.model.ArtistDetail? = null
            var from: String? = null
            for (src in order) {
                val got = runCatching { src.artistDetail(artistId) }.getOrElse {
                    YLog.w("artist", "${src.displayName} 拉音乐人 $artistId 失败: ${it.message}")
                    null
                }
                if (got != null) { detail = got; from = src.displayName; break }
            }
            update { it.copy(artistDetail = detail, artistLoading = false) }
            if (detail != null) {
                YLog.i("artist", "音乐人 ${detail.name}($artistId) 来自 $from")
            } else {
                YLog.w("artist", "音乐人 $artistId 没拿到数据：${order.size} 个音乐源都没给（网易云未登录会 -462，其余源可能不支持歌手 id）")
            }
        }
    }

    fun closeArtist() {
        update { it.copy(artistDetail = null, artistLoading = false) }
    }

    /** 扫一遍本机音频库，写进 state 供本地音乐页展示 */
    fun refreshLocal() {
        if (snapshot().localLoading) return
        val ctx = getApplication<Application>()
        update { it.copy(localLoading = true) }
        viewModelScope.launch {
            if (!LocalLibrary.hasPermission(ctx)) {
                YLog.w("local", "没有读取音频权限，跳过扫描")
                update { it.copy(localLoading = false, localPermission = false) }
                return@launch
            }
            val songs = runCatching { LocalLibrary.scan(ctx) }.getOrElse {
                YLog.e("local", "本地扫描异常", it)
                emptyList()
            }
            update {
                it.copy(localSongs = songs, localLoading = false, localPermission = true)
            }
        }
    }

    override fun onCleared() {
        play.clear()
        super.onCleared()
    }
}
