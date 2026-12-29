package com.yanchi.music.ui

import com.yanchi.music.data.model.Song
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.yanchi.music.ui.components.AppTab
import com.yanchi.music.ui.components.BottomNav
import com.yanchi.music.ui.components.MiniPlayer
import com.yanchi.music.ui.screens.DiscoverScreen
import com.yanchi.music.ui.screens.LiveScreen
import com.yanchi.music.ui.screens.MineScreen
import com.yanchi.music.ui.screens.MusicScreen
import com.yanchi.music.ui.screens.AlbumDetailScreen
import com.yanchi.music.ui.screens.ArtistScreen
import com.yanchi.music.ui.screens.search.SearchScreen
import com.yanchi.music.ui.screens.VideoScreen

/**
 * 内容区：发现 / 音乐 / 我的 / 视频 / 直播 五栏 + 搜索页 + 专辑页 + 音乐人页，
 * 底下挂迷你播放条与底部导航。
 */
@Composable
internal fun AppContent(
    state: UiState,
    actions: AppActions,
    shell: AppShell,
    history: List<Song>,
    onMvHistory: (List<com.yanchi.music.data.model.MvItem>) -> Unit,
    darkTheme: Boolean,
    livePrimaryId: String,
    videoStartPage: Int,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                // 专辑页压在搜索页之上：点专辑卡后整屏进来，返回就退回搜索页
                state.albumLoading || state.albumDetail != null -> AlbumDetailScreen(
                    state = state,
                    onPlay = { song ->
                        val d = state.albumDetail
                        if (d != null) actions.onPlayFrom(d.songs, song, d.name, d.coverUrl) else actions.onPlay(song)
                    },
                    onPlayAll = {
                        state.albumDetail?.let { actions.onPlayAll(it.songs, it.name, it.coverUrl) }
                    },
                    onShuffleAll = {
                        state.albumDetail?.let { actions.onShuffleAll(it.songs, it.name, it.coverUrl) }
                    },
                    onToggleFavorite = { actions.onToggleFavorite(it) },
                    onBack = actions.onCloseAlbum,
                )

                // 音乐人页：和专辑页同级，压在搜索页之上
                state.artistLoading || state.artistDetail != null -> ArtistScreen(
                    detail = state.artistDetail,
                    loading = state.artistLoading,
                    currentKey = state.current?.let { it.sourceId + "|" + it.id },
                    favorites = state.favorites,
                    onPlay = { song ->
                        val d = state.artistDetail
                        if (d != null) actions.onPlayFrom(d.songs, song, d.name, d.coverUrl) else actions.onPlay(song)
                    },
                    onPlayAll = {
                        state.artistDetail?.let { actions.onPlayAll(it.songs, it.name, it.coverUrl) }
                    },
                    onShuffleAll = {
                        state.artistDetail?.let { actions.onShuffleAll(it.songs, it.name, it.coverUrl) }
                    },
                    onToggleFavorite = { song -> actions.onToggleFavorite(song) },
                    onPlayNext = actions.onPlayNext,
                    onOpenAlbum = actions.onOpenAlbum,
                    onBack = actions.onCloseArtist,
                )

                shell.searchOpen -> SearchScreen(
                    state = state,
                    onQueryChange = actions.onQueryChange,
                    onSearch = actions.onSearch,
                    onPlay = actions.onPlay,
                    onBack = { shell.searchOpen = false },
                    onPlayNext = actions.onPlayNext,
                    onToggleFavorite = { actions.onToggleFavorite(it) },
                    onLoadMore = actions.onLoadMore,
                    onLoadMoreMv = actions.onLoadMoreSearchMv,
                    onSelectMode = actions.onSelectMode,
                    onOpenArtist = actions.onOpenArtist,
                    onOpenAlbum = actions.onOpenAlbum,

                    onOpenMv = { mv ->
                        com.yanchi.music.data.local.MvHistory.add(context, mv)
                        onMvHistory(com.yanchi.music.data.local.MvHistory.list(context))
                        actions.onOpenMv(mv)
                    },
                )

                shell.tab == AppTab.Video -> VideoScreen(
                    onOpenAuthor = { mv ->
                        // B 站用 mid，抖音按 sec_uid 开（它的主页接口只认 sec_uid，mid 恒为 0）
                        if (mv.authorMid > 0L) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(
                                mv.authorMid,
                                mv.author,
                                mv.authorSecUid,
                            )
                        } else if (mv.authorSecUid.isNotBlank()) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(0L, mv.author, mv.authorSecUid)
                        }
                    },
                    video = state.discoverVideo,
                    loading = state.discoverLoading,
                    error = state.discoverError,
                    onOpen = { mv ->
                        com.yanchi.music.data.local.MvHistory.add(context, mv)
                        onMvHistory(com.yanchi.music.data.local.MvHistory.list(context))
                        actions.onOpenMv(mv)
                    },
                    onOpenAt = { mv, ms ->
                        com.yanchi.music.data.local.MvHistory.add(context, mv)
                        onMvHistory(com.yanchi.music.data.local.MvHistory.list(context))
                        actions.onOpenMvAt(mv, ms)
                    },
                    startPosOf = actions.onVideoStartPos,
                    onSavePos = actions.onSaveVideoPos,
                    startPage = videoStartPage,
                    onSavePage = actions.onSaveVideoPage,
                    onLoad = actions.onLoadVideo,
                    onLoadMore = actions.onLoadMoreVideo,
                    streams = state.videoStreams,
                    onNeedStream = actions.onNeedVideoStream,
                    onNeedSocial = actions.onNeedVideoSocial,
                    social = state.mvSocialUi(),
                    socialActions = mvSocialActions(actions) { c ->
                        if (c.userSecUid.isNotBlank()) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(0L, c.user, c.userSecUid)
                        } else if (c.userMid > 0L) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(c.userMid, c.user)
                        }
                    },
                    streamsError = state.videoStreamErrors,
                    onRetryStream = actions.onRetryVideoStream,
                    onStreamBroken = actions.onVideoStreamBroken,
                    onFailoverStream = actions.onFailoverVideoStream,
                    // 被全屏播放页或其它覆盖层盖住、或者已经切到别的 tab，这一页都不算「当前页面」。
                    // 少了最后一个条件就是「切到我的/音乐 tab 视频还在后台继续播」的病根。
                    active = state.playingMv == null && shell.overlays.isEmpty() && shell.tab == AppTab.Video,
                    playerOpen = state.playingMv != null,
                )

                shell.tab == AppTab.Discover -> DiscoverScreen(
                    history = history,
                    onOpenSearch = {
                        actions.onResetSearch()
                        shell.searchOpen = true
                    },
                    onPickWord = { word ->
                        actions.onResetSearch()
                        actions.onQueryChange(word)
                        actions.onSearch()
                        shell.searchOpen = true
                    },
                    onPlay = actions.onPlay,
                    tab = state.discoverTab,
                    mv = state.discoverMv,
                    mvCat = state.discoverMvCat,
                    mvCats = com.yanchi.music.data.source.VideoSource.MV_CATS,
                    bookCat = state.discoverBookCat,
                    bookCats = com.yanchi.music.data.discover.ShelfHub.bookCategories(),
                    bookModules = state.discoverBookModules,
                    hosts = state.discoverHosts,
                    radios = state.discoverRadios,
                    radioRegions = state.discoverRadioRegions,
                    radioRegion = state.discoverRadioRegion,
                    tabLoading = state.discoverLoading || state.discoverRefreshing,
                    tabHasMore = state.discoverHasMore,
                    tabError = state.discoverError,
                    onTab = actions.onDiscoverTab,
                    onMvCat = actions.onDiscoverMvCat,
                    onBookCat = actions.onDiscoverBookCat,
                    onRadioRegion = actions.onDiscoverRadioRegion,
                    onLoadMore = actions.onDiscoverMore,
                    onOpenMv = { mv ->
                        com.yanchi.music.data.local.MvHistory.add(context, mv)
                        onMvHistory(com.yanchi.music.data.local.MvHistory.list(context))
                        actions.onOpenMv(mv)
                    },
                    onOpenAlbum = { hit ->
                        // 电台卡片是「直播频率」还是「节目专辑」，由产出它的源自己申报
                        // （以前这里写 `hit.sourceId == "qingting"`，换个站就 404）；
                        // 荔枝主播用的是 host，点进去要的是主播详情页
                        if (com.yanchi.music.data.discover.ShelfHub.isLiveRadio(hit)) {
                            actions.onPlayLiveRadio(hit.sourceId, hit.id, hit.name, hit.coverUrl)
                        } else {
                            actions.onMarkQueueKind(hit.kind)
                            actions.onOpenAlbum(hit.id, hit.sourceId)
                        }
                    },
                )

                shell.tab == AppTab.Live -> LiveScreen(
                    rooms = state.liveRooms,
                    loading = state.liveLoading,
                    refreshing = state.liveRefreshing,
                    query = state.liveQuery,
                    error = state.liveError,
                    hasMore = state.liveHasMore,
                    onRefresh = { actions.onLoadLive(true) },
                    onLoadMore = { actions.onLoadMoreLive() },
                    onSearch = { q: String -> actions.onSearchLive(q) },
                    onClearSearch = { actions.onClearLiveSearch() },
                    onOpen = { room: com.yanchi.music.data.model.LiveRoom -> shell.overlays = shell.overlays + Overlay.LiveRoom(room) },
                    areas = state.liveAreas,
                    parent = state.liveParent,
                    area = state.liveArea,
                    sort = state.liveSort,
                    answered = state.liveAnswered,
                    onSelectParent = { id: String -> actions.onSelectLiveParent(id) },
                    onSelectArea = { id: String -> actions.onSelectLiveArea(id) },
                    onSelectSort = { s: String -> actions.onSelectLiveSort(s) },
                    followed = state.liveFollowed,
                    followSelected = state.liveFollowSelected,
                    onSelectFollow = actions.onSelectLiveFollow,
                    primaryId = livePrimaryId,
                    onSwitchPrimary = actions.onSwitchLivePrimary,
                    onEnsurePrimary = actions.onEnsureLivePrimary,
                )

                shell.tab == AppTab.Music -> MusicScreen(
                    current = state.current,
                    queue = state.queue,
                    queueIndex = state.queueIndex,
                    quality = state.currentQuality,
                    selectedQuality = state.quality,
                    onSelectQuality = actions.onSelectQuality,
                    isPlaying = state.isPlaying,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    onToggle = actions.onToggle,
                    onExpand = {
                        com.yanchi.music.core.log.YLog.i("ui", "MusicScreen 封面 -> 展开播放页")
                        actions.onExpand()
                    },
                    onPlayIndex = actions.onPlayInQueue,
                    repeatMode = state.repeatMode,
                    onCycleRepeatMode = actions.onCycleRepeatMode,
                    queueCover = state.queueCover,
                    queueTitle = state.queueTitle,
                    onNext = actions.onNext,
                    onPrev = actions.onPrev,
                    hotState = state.hotState,
                    lyrics = state.lyrics,
                    onLoadHot = actions.onLoadHot,
                    onPlayMode = actions.onPlayMode,
                    onOpenSources = { shell.push(Overlay.Sources) },
                )

                else -> MineScreen(
                    history = history,
                    onPlay = actions.onPlay,
                    onOpenFavorites = {
                        com.yanchi.music.core.log.YLog.i("ui", "点击我喜欢的音乐")
                        shell.push(Overlay.Playlist("favorites"))
                    },
                    onOpenRecent = {
                        com.yanchi.music.core.log.YLog.i("ui", "点击最近播放")
                        shell.push(Overlay.Playlist("recent"))
                    },
                    onOpenPlaylist = { id ->
                        com.yanchi.music.core.log.YLog.i("ui", "打开本机歌单 $id")
                        shell.push(Overlay.Playlist("pl:$id"))
                    },
                    onOpenDiscover = { shell.tab = AppTab.Discover },
                    onOpenSettings = {
                        com.yanchi.music.core.log.YLog.i("ui", "点击设置")
                        shell.push(Overlay.Settings)
                    },
                    darkTheme = darkTheme,
                )
            }
        }

        val current = state.current
        // 音乐 tab 在播时整页已经是播放器（封面/进度/播放列表都在），底下再压一条
        // 迷你条就是同一个歌重复两遍；搜索态仍要留，那是另一套内容区
        val showMiniPlayer = current != null &&
            !(shell.tab == AppTab.Music && !shell.searchOpen) &&
            !(shell.tab == AppTab.Discover && !shell.searchOpen) &&
            !(shell.tab == AppTab.Mine && !shell.searchOpen) &&
            !(shell.tab == AppTab.Video && !shell.searchOpen) &&
            !(shell.tab == AppTab.Live && !shell.searchOpen)
        // 搜索页也留一条迷你播放条：以前搜索态下没有进播放页的路，点了歌只能听不能看
        if (showMiniPlayer) {
            MiniPlayer(
                song = current,
                isPlaying = state.isPlaying,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                onToggle = actions.onToggle,
                onExpand = {
                    com.yanchi.music.core.log.YLog.i("ui", "MiniPlayer 展开播放页")
                    actions.onExpand()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (!shell.searchOpen) {
            BottomNav(
                current = shell.tab,
                onSelect = { selected ->
                    // 模拟器上长期分不清「点了没反应」和「事件被系统丢了」：留一行日志，点了就有痕
                    com.yanchi.music.core.log.YLog.i("ui", "点 tab -> ${selected.label}")
                    shell.tab = selected
                    // 点「音乐」时如果正在播放，直接进全屏播放页，和汽水一致
                    if (selected == AppTab.Music && state.current != null) actions.onExpand()
                },
            )
        }
    }
}
