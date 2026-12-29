package com.yanchi.music.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.VideoSource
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
    private var snap: UiState = UiState(
        favorites = Favorites.all(),
        // 「我关注的」本地表先读出来，不依赖站点也能显示
        liveFollowed = com.yanchi.music.data.local.LiveFollows.rooms(),
        liveFollowKeys = com.yanchi.music.data.local.LiveFollows.keys(),
        // MV tab 没有从任何内容点进来时的落脚站：问 MV 主力源槽，不在状态里写死某个站。
        // 槽位那边有三級回退（用户指定 → 同类第一个开着的 → 按优先级），空串也不会把 MV 页整空。
        mvPlatform = SourceRegistry.primary(SourceSlot.MV)?.id.orEmpty(),
    )

    /**
     * 五个域各一条流。谁写哪一片，谁就让那一片的订阅者醒来；
     * 对外仍然只暴露一个 `state: StateFlow<UiState>`，UI 侧 0 改动。
     */
    private val playerFlow = MutableStateFlow(snap.playerUi())
    private val searchFlow = MutableStateFlow(snap.searchUi())
    private val videoFlow = MutableStateFlow(snap.videoUi())
    private val discoverFlow = MutableStateFlow(snap.discoverUi())
    private val shellFlow = MutableStateFlow(snap.shellUi())
    private val liveFlow = MutableStateFlow(snap.liveUi())

    val state: StateFlow<UiState> =
        // liveFlow 并到 shellFlow 那一路里再 combine：Kotlin 的 combine 只有到五路的
        // 具名重载，六路会落到 vararg 版本、lambda 只剩一个 Array 参数。语义不变——
        // 任一域变化就重新发一次快照。
        combine(
            playerFlow,
            searchFlow,
            videoFlow,
            discoverFlow,
            combine(shellFlow, liveFlow) { _, _ -> Unit },
        ) { _, _, _, _, _ -> snap }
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
            val lv = next.liveUi()
            if (lv != liveFlow.value) liveFlow.value = lv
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
    fun playLiveRadio(sourceId: String, radioId: String, name: String, cover: String?) =
        play.playLiveRadio(sourceId, radioId, name, cover)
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
        videoOf = { id -> SourceRegistry.video(id) },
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
            val src = videoSource()
            if (src == null) {
                com.yanchi.music.core.log.YLog.w("mv", "直达 $want 失败：视频源没开")
                return@launch
            }
            for (p in 0..2) {
                val hit = runCatching { src.feed(p, 20) }.getOrNull()
                    ?.firstOrNull { it.id == want }
                if (hit != null) {
                    com.yanchi.music.core.log.YLog.i("mv", "直达 $want：在 videoFeed($p) 命中 -> ${hit.title}")
                    openMv(hit, startMs = atMs)
                    return@launch
                }
            }
            val meta = runCatching { src.byBvid(want) }.getOrNull()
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

    /** 评论读失败后点重试（现签源重来一次） */
    fun retryComments() = video.retryComments()
    fun closeComments() = video.closeComments()
    fun loadMoreComments() = video.loadMoreComments()
    fun loadReplies(c: com.yanchi.music.data.model.VideoComment) = video.loadReplies(c)
    fun collapseReplies(c: com.yanchi.music.data.model.VideoComment) = video.collapseReplies(c)
    fun likeComment(c: com.yanchi.music.data.model.VideoComment) = video.likeComment(c)
    fun setReplyTarget(c: com.yanchi.music.data.model.VideoComment) = video.setReplyTarget(c)
    fun clearReplyTarget() = video.clearReplyTarget()
    fun submitComment(
        text: String,
        images: List<com.yanchi.music.data.model.CommentImage> = emptyList(),
    ) = video.submitComment(text, images)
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
    )

    // ==== 直播域：实现在 ui/live/LiveController.kt，这里只留薄转发 ====

    internal val live = com.yanchi.music.ui.live.LiveController(
        scope = viewModelScope,
        read = { snapshot() },
        write = { update(it) },
    )

    fun loadLive(refresh: Boolean = false) = live.load(refresh)
    fun loadMoreLive() = live.loadMore()
    fun searchLive(q: String) = live.search(q)
    fun clearLiveSearch() = live.clearSearch()
    fun loadLiveAreas() = live.loadAreas()
    fun selectLiveParent(id: String) = live.selectParent(id)
    fun selectLiveArea(id: String) = live.selectArea(id)
    fun selectLiveSort(sort: String) = live.selectSort(sort)
    fun selectLiveFollow() = live.selectFollow()
    fun switchLivePrimary(id: String) = live.switchPrimary(id)
    /** 进直播页时核对分区树是不是当前主力源拉的（内容源页改过就要重拉） */
    fun ensureLivePrimary(id: String) = live.ensurePrimary(id)
    fun livePrimaryId(): String = com.yanchi.music.core.source.PrimarySource.of(
        com.yanchi.music.core.source.SourceSlot.LIVE,
    )
    fun toggleLiveFollow(room: com.yanchi.music.data.model.LiveRoom) = live.toggleFollow(room)
    fun setLiveForeground(on: Boolean) = live.setForeground(on)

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
            // 先问「卡片所属源」，问不到再由 hub 按顺序兜底；界面不再自己 byId + 直调
            val detail = com.yanchi.music.data.discover.ContentHub.albumDetail(albumId, sourceId)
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
        // 中间层的翻页游标跟着一起清：不清的话下次打开搜索页输同一个词，
        // 第一页拿到的会是上次翻到一半的续页
        com.yanchi.music.data.discover.ContentHub.reset()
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
        // 切 tab 先清掉上一条提示：搜歌失败的红条不该挂在「视频」tab 上，
        // 那是上一次查询的结果，跟这一栏没关系。清完再按新档位重搜。
        update { it.copy(searchMode = mode, notice = null) }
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
            val paged = runCatching {
                if (cat == "推荐") {
                    com.yanchi.music.data.discover.ContentHub.mvFeed(SourceSlot.MV, page = 0, size = 20)
                } else {
                    com.yanchi.music.data.discover.ContentHub.videos(SourceSlot.MV, cat, page = 0, size = 20)
                }
            }.getOrNull()
            val items = paged?.items.orEmpty()
            val issues = paged?.issues.orEmpty()
            update {
                it.copy(
                    discoverMv = items,
                    discoverMvPage = 0,
                    discoverLoading = false,
                    discoverHasMore = paged?.hasMore == true,
                    discoverError = if (items.isEmpty() && issues.isNotEmpty()) hubIssueText(issues) else null,
                )
            }
        }
    }

    fun setBookCategory(catId: String) {
        if (snapshot().discoverBookCat == catId) return
        update { it.copy(discoverBookCat = catId, discoverBookModules = emptyList(), discoverLoading = true) }
        viewModelScope.launch {
            var err: String? = null
            // 书架归中间层：谁来给听书分类、热销榜怎么拉，都是 ShelfHub 的事
            val modules = runCatching { com.yanchi.music.data.discover.ShelfHub.bookShelf(catId) }
                .onFailure {
                    err = "这个分类没拉到：${it.message?.take(60) ?: it::class.simpleName}"
                    YLog.w("discover", "听书分类 $catId 失败：${it.message}")
                }.getOrDefault(emptyList())
            // 只有「请求失败」才报原因；请求成功但真没内容，不编一个错误出来
            update { it.copy(discoverBookModules = modules, discoverLoading = false, discoverError = if (modules.isEmpty()) err else null) }
        }
    }

    fun setRadioRegion(regionId: String) {
        if (snapshot().discoverRadioRegion == regionId) return
        update { it.copy(discoverRadios = emptyList(), discoverRadioRegion = regionId, discoverLoading = true) }
        viewModelScope.launch {
            var err: String? = null
            val list = runCatching { com.yanchi.music.data.discover.ShelfHub.radioShelf(regionId) }
                .onFailure {
                    err = "这个地区的电台没拉到：${it.message?.take(60) ?: it::class.simpleName}"
                    YLog.w("discover", "电台地区 $regionId 失败：${it.message}")
                }.getOrDefault(emptyList())
            update { it.copy(discoverRadios = list, discoverLoading = false, discoverError = if (list.isEmpty()) err else null) }
        }
    }

    fun loadDiscover(refresh: Boolean) {
        val st = snapshot()
        // 上一轮的失败提示不能带进这一轮：换 tab / 下拉刷新都要从干净状态开始算
        update { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh, discoverError = null) }
        viewModelScope.launch {
            when (st.discoverTab) {
                DiscoverTab.MV -> {
                    // 视频站不再单独走 B 站：源在接口上申报 videoSearch/videoFeed，
                    // 主力优先、备用补量、去重、失败收敛全归中间层（B 站关掉时抖音也能顶出来）
                    val paged = runCatching {
                        if (st.discoverMvCat == "推荐") {
                            com.yanchi.music.data.discover.ContentHub.mvFeed(SourceSlot.MV, page = 0, size = 20)
                        } else {
                            com.yanchi.music.data.discover.ContentHub.videos(SourceSlot.MV, st.discoverMvCat, page = 0, size = 20)
                        }
                    }.getOrNull()
                    val list = paged?.items.orEmpty()
                    update {
                        it.copy(
                            discoverMv = list,
                            discoverMvPage = 0,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                            discoverHasMore = paged?.hasMore == true,
                        )
                    }
                    if (list.isEmpty() && !paged?.issues.isNullOrEmpty()) {
                        update { it.copy(discoverError = hubIssueText(paged!!.issues)) }
                    }
                }
                DiscoverTab.BOOK -> {
                    // 听书主力源决定这一屏是谁：蜻蜓提供分类维度的书架，别的源只有卡片流。
                    // 以前这里无条件问蜻蜓——用户把主力换成喜马拉雅，这一屏还是蜻蜓的内容。
                    val primary = SourceRegistry.primary(SourceSlot.AUDIOBOOK)
                    // 哪一家能给「分类书架」由中间层说（现在只有蜻蜓，换站不用改这里）
                    val shelfId = com.yanchi.music.data.discover.ShelfHub.books()?.id
                    val shelfName = com.yanchi.music.data.discover.ShelfHub.books()?.shelfName ?: "听书"
                    val hubPaged = if (primary != null && primary.id != shelfId) {
                        runCatching {
                            com.yanchi.music.data.discover.ContentHub.feed(
                                MediaKind.AUDIOBOOK, page = 0, size = 24,
                                sources = SourceRegistry.primaryFirst(
                                    SourceSlot.AUDIOBOOK,
                                    SourceRegistry.enabled(MediaKind.AUDIOBOOK),
                                ),
                            )
                        }.onFailure { YLog.w("discover", "听书卡片流失败：${it.message}") }.getOrNull()
                    } else null
                    val cards = hubPaged?.items.orEmpty()
                    val useShelf = shelfId != null && (primary == null || primary.id == shelfId)
                    // 以前 runCatching{}.getOrDefault(emptyList()) 把失败和「这栏真没内容」混成一件事，
                    // 用户看到的是空屏、没有任何原因。现在把失败单独记下来，只在屏幕上真的空的时候说。
                    var qtError: String? = null
                    val modules = when {
                        primary != null && primary.id != shelfId ->
                            if (cards.isEmpty()) emptyList() else listOf(Shelf(primary.displayName + " · 热门听书", cards))
                        !useShelf -> emptyList()
                        else -> runCatching {
                            com.yanchi.music.data.discover.ShelfHub.bookShelf(st.discoverBookCat)
                        }.onFailure {
                            qtError = "${shelfName}的分类书架没拉到：${it.message?.take(60) ?: it::class.simpleName}"
                            YLog.w("discover", "听书分类书架失败：${it.message}")
                        }.getOrDefault(emptyList())
                    }
                    val hubIssues = hubPaged?.issues.orEmpty()
                    update {
                        it.copy(
                            discoverBookModules = modules,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                            discoverHasMore = false,
                            discoverError = when {
                                modules.isNotEmpty() -> null
                                hubIssues.isNotEmpty() -> hubIssueText(hubIssues)
                                qtError != null -> qtError
                                else -> null
                            },
                        )
                    }
                }
                DiscoverTab.RADIO -> {
                    // 电台主力源决定首屏：能给「按地区」电台架的源（ShelfHub 说哪家）走区域架，
                    // 别的源只能给卡片流
                    val primary = SourceRegistry.primary(SourceSlot.RADIO)
                    val shelf = com.yanchi.music.data.discover.ShelfHub.radios()
                    val shelfName = shelf?.shelfName ?: "电台"
                    val useShelf = shelf != null && (primary == null || primary.id == shelf.id)
                    // 主播流不再写死荔枝：谁在这一类里、并且能「换一批」，就各自交自己的。
                    // 混合、去重、分页游标都归中间层（和搜索页的卡同一套），这里只关心「这一屏要几张」
                    var regionError: String? = null
                    // 地区架先拉地区：默认「还没选」时落到源给的第一个地区
                    val regions = if (!useShelf) emptyList() else runCatching {
                        com.yanchi.music.data.discover.ShelfHub.radioRegions()
                    }.getOrDefault(emptyList())
                    val regionId = st.discoverRadioRegion
                        .takeIf { it.isNotBlank() && regions.any { r -> r.second == it } }
                        ?: regions.firstOrNull()?.second.orEmpty()
                    val radios = if (!useShelf) emptyList() else runCatching {
                        com.yanchi.music.data.discover.ShelfHub.radioShelf(regionId)
                    }.onFailure {
                        regionError = "${shelfName}的电台架没拉到：${it.message?.take(60) ?: it::class.simpleName}"
                        YLog.w("discover", "电台地区架失败：${it.message}")
                    }.getOrDefault(emptyList())
                    val hostPaged = runCatching {
                        com.yanchi.music.data.discover.ContentHub.feed(
                            MediaKind.RADIO, page = 0, size = 24,
                            sources = SourceRegistry.primaryFirst(SourceSlot.RADIO, SourceRegistry.enabled(MediaKind.RADIO)),
                        )
                    }.onFailure { YLog.w("discover", "电台主播流失败：${it.message}") }.getOrNull()
                    val hosts = hostPaged?.items.orEmpty()
                    val hostIssues = hostPaged?.issues.orEmpty()
                    update {
                        it.copy(
                            discoverRadios = radios,
                            discoverRadioRegions = regions,
                            discoverRadioRegion = regionId,
                            discoverHosts = hosts,
                            discoverHostPage = 0,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverLoadedFor = st.discoverTab,
                            discoverError = when {
                                radios.isNotEmpty() || hosts.isNotEmpty() -> null
                                hostIssues.isNotEmpty() -> hubIssueText(hostIssues)
                                regionError != null -> regionError
                                else -> null
                            },
                        )
                    }
                }
                DiscoverTab.RECOMMEND -> {
                    // 推荐栏的数据在 `DiscoverScreen` 自己手里（HotRecommend 卡片 + 缓存），
                    // 这里**不要**再往 `results` 里写：`results` 是搜索结果字段，
                    // 写进去等于「进一次发现页，搜索页的结果被推荐歌单顶掉」。
                    // 以前这里还白跑一次 `Recommend.load(20)`，结果没人读。
                    update { it.copy(discoverLoading = false, discoverRefreshing = false, discoverLoadedFor = st.discoverTab, discoverHasMore = false) }
                }
            }
        }
    }

    fun loadMoreDiscover() {
        val s = snapshot()
        if (s.discoverLoading || s.discoverRefreshing || !s.discoverHasMore) return
        when (s.discoverTab) {
            DiscoverTab.MV -> {
                // MV 一栏以前是「一次到底」：滚到底没有下一页，也没有 hasMore 的出处。
                // 现在页码交给中间层，各源自己的游标在那边记着，不会重拿第一页。
                val next = s.discoverMvPage + 1
                update { it.copy(discoverLoading = true) }
                viewModelScope.launch {
                    val paged = runCatching {
                        if (s.discoverMvCat == "推荐") {
                            com.yanchi.music.data.discover.ContentHub.mvFeed(SourceSlot.MV, next, 20)
                        } else {
                            com.yanchi.music.data.discover.ContentHub.videos(SourceSlot.MV, s.discoverMvCat, next, 20)
                        }
                    }.getOrNull()
                    val add = paged?.items.orEmpty()
                    update {
                        it.copy(
                            discoverMv = it.discoverMv + add,
                            discoverMvPage = next,
                            discoverLoading = false,
                            discoverHasMore = paged?.hasMore == true,
                        )
                    }
                    YLog.i("discover", "MV 第 $next 页 +${add.size}（${paged?.answered?.joinToString("/").orEmpty()}）")
                }
            }
            DiscoverTab.BOOK, DiscoverTab.RADIO -> update { it.copy(discoverLoading = false) }
            // 推荐栏没有「下一页」：卡片是本地缓存 + 一次热词拉取，没有分页语义。
            // 以前这里空转一个 loading 又立刻关掉，用户看到转圈却什么都不会加载。
            DiscoverTab.RECOMMEND -> Unit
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
    internal fun videoSource(): VideoSource? {
        (SourceRegistry.primary(SourceSlot.MV) as? VideoSource)?.let { return it }
        (SourceRegistry.primary(SourceSlot.VIDEO) as? VideoSource)?.let { return it }
        return SourceRegistry.enabled(MediaKind.VIDEO).firstOrNull { it is VideoSource } as? VideoSource
    }

    /**
     * 中间层给的失败清单 → 一句人话（发现页的错误条用）。
     * 界面只认 `SourceIssue`（源名 + 分类 + 原文），不 catch 各源异常类型。
     */
    private fun hubIssueText(issues: List<com.yanchi.music.data.discover.SourceIssue>): String {
        val body = issues.groupBy { it.label }.toList().sortedByDescending { it.second.size }
            .take(2).joinToString("；") { (label, list) ->
                val top = list.take(3).joinToString("、") { it.displayName }
                val more = if (list.size > 3) " 等 ${list.size} 个" else ""
                "$label $top$more"
            }
        return "${issues.size} 个源没成：$body"
    }

    /**
     * 音乐人页：点搜索结果里的歌手卡进来。
     *
     * 取数交给 `ContentHub`：它先问「这张卡来自哪个源」（[fromSourceId]），问不到再按主力顺序兜底。
     * 界面这一层不再关心有几家能给、谁先谁后，也不再认识任何具体源类。
     */
    fun openArtist(artistId: String, fromSourceId: String? = null) {
        update { it.copy(artistLoading = true) }
        viewModelScope.launch {
            val detail = com.yanchi.music.data.discover.ContentHub.artistDetail(artistId, fromSourceId)
            update { it.copy(artistDetail = detail, artistLoading = false) }
            if (detail == null) {
                YLog.w("artist", "音乐人 $artistId 没拿到数据：来源=$fromSourceId，兜底也都没给")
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
