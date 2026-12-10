package com.yanchi.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.zIndex
import com.yanchi.music.core.auth.LoginGate
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.PlayHistory
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.launch
import com.yanchi.music.ui.components.AppTab
import com.yanchi.music.ui.components.BottomNav
import com.yanchi.music.ui.components.MiniPlayer
import com.yanchi.music.ui.screens.CacheScreen
import com.yanchi.music.ui.screens.DiscoverScreen
import com.yanchi.music.ui.screens.HistoryScreen
import com.yanchi.music.ui.screens.LocalScreen
import com.yanchi.music.ui.screens.LogScreen
import com.yanchi.music.ui.screens.LoginWebViewScreen
import com.yanchi.music.ui.screens.MineScreen
import com.yanchi.music.ui.screens.MvPlayerScreen
import com.yanchi.music.ui.screens.MusicScreen
import com.yanchi.music.ui.screens.PlayerScreen
import com.yanchi.music.ui.screens.PlaylistScreen
import com.yanchi.music.ui.screens.QueueSheet
import com.yanchi.music.ui.screens.AlbumDetailScreen
import com.yanchi.music.ui.screens.ArtistScreen
import com.yanchi.music.ui.screens.SearchScreen
import com.yanchi.music.ui.screens.SettingsScreen
import com.yanchi.music.ui.screens.SourcesScreen
import com.yanchi.music.ui.screens.VideoScreen

/**
 * 覆盖层页面。页面之间的关系只有一条：越靠后进入的越在上面。
 * 以前这里是六个互不相干的布尔值（sourcesOpen / logsOpen / cacheOpen / localOpen ...），
 * 谁压谁全靠 if 先后顺序，登录页套在音源页上还要写 `sourcesOpen && loginSpec == null` 这种补丁。
 * 收成一个栈之后，叠层顺序、返回键该退哪一层，都只由栈决定。
 */
sealed interface Overlay {
    data object Settings : Overlay
    data object Sources : Overlay
    data object Logs : Overlay
    data object Cache : Overlay
    data object Local : Overlay
    data class Playlist(val kind: String) : Overlay
    data class Login(val spec: LoginSpec) : Overlay
}

/**
 * 整体页面框架：发现 / 音乐 / 我的 三个 tab + 搜索页 + 全屏播放页 + 覆盖层栈。
 * 页面层级按汽水移动版来：底部导航常驻，播放条压在导航之上，播放页整屏覆盖。
 */
@Composable
fun AppScaffold(
    state: UiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPlay: (Song) -> Unit,
    onPlayInQueue: (Int) -> Unit,
    onCycleRepeatMode: () -> Unit,
    onSelectQuality: (com.yanchi.music.data.model.Quality) -> Unit,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleFavorite: (Song) -> Boolean,
    onRotate: () -> Unit,
    onRefreshLocal: () -> Unit,
    onPlayLocalAt: (Int) -> Unit,
    onRequestLocalPermission: () -> Unit,
    onLoadMore: () -> Unit = {},
    onMvMode: (Boolean) -> Unit = {},
    onVideoMode: (Boolean) -> Unit = {},
    onLoadVideo: () -> Unit = {},
    onLoadMoreVideo: () -> Unit = {},
    onOpenMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 关掉 MV 视频页 */
    onCloseMv: () -> Unit = {},
    onPickQuality: (com.yanchi.music.data.model.MvVariant) -> Unit = {},
    onNeedVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onRetryVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onVideoStreamBroken: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onQualityFailed: () -> Unit = {},
    onToggleBackgroundPlay: () -> Unit = {},
    /** 播放页「重试」：重新解析这条的直链（抖音会重新现签） */
    onRetryMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 打开搜索页前把上一轮的查询/结果/模式清掉 */
    onResetSearch: () -> Unit = {},
    onBookMode: (Boolean) -> Unit = {},
    onRadioMode: (Boolean) -> Unit = {},
    onPlayFrom: (List<Song>, Song, String?, String?) -> Unit = { _, song, _, _ -> onPlay(song) },
    onPlayAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    onShuffleAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    onMarkQueueKind: (String) -> Unit = {},
    onCloseAlbum: () -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onCloseArtist: () -> Unit = {},
    darkTheme: Boolean = true,
    onToggleTheme: (Boolean) -> Unit = {},
    /** 进音乐页时铺热歌榜并开播 */
    onEnsureHotQueue: () -> Unit = {},
    onLoadHot: () -> Unit = {},
    /** 发现页导航条切换 / 下拉刷新该栏 / 触底续页 */
    onDiscoverTab: (DiscoverTab) -> Unit = {},
    onDiscoverRefresh: () -> Unit = {},
    onDiscoverMore: () -> Unit = {},
    onDiscoverMvCat: (String) -> Unit = {},
    onDiscoverBookCat: (String) -> Unit = {},
    onDiscoverRadioRegion: (String) -> Unit = {},
    /** 调试直达：启动就把某源的登录页推上来（adbutil --es yanting_login migu） */
    initialLogin: String? = null,
) {
    val context = LocalContext.current
    // 启动落在「音乐」页（用户要求）：进来就能看播放台和热歌榜，发现页退回第二入口
    var tab by rememberSaveable { mutableStateOf(AppTab.Music) }
    // 搜索页是「替换内容区」而不是覆盖层：它没有底部导航，但要保留迷你播放条
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var overlays by remember { mutableStateOf<List<Overlay>>(emptyList()) }

    val loginScope = rememberCoroutineScope()

    /**
     * 打开登录入口：先探一次「账号还在不在」。
     * 懒人这类站的登录页不自带跳转，登录着也永远停在表单上 —— 由这里决定开首页还是开登录页。
     */
    fun openLogin(spec: LoginSpec) {
        loginScope.launch {
            val resolved = LoginGate.resolve(context, spec)
            overlays = overlays + Overlay.Login(resolved)
        }
    }

    // 调试直达登录页：启动和 onNewIntent 都能触发，同一个 id 只推一次
    var openedDirectLogin by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(initialLogin) {
        val id = initialLogin
        runCatching {
            java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "direct.txt").writeText(
                "initialLogin=" + id + " specFound=" +
                    (id != null && com.yanchi.music.core.auth.LoginSpecs.byId(id) != null) +
                    " every=" + com.yanchi.music.core.auth.LoginSpecs.every.map { it.sourceId },
            )
        }
        if (id != null && id != openedDirectLogin) {
            openedDirectLogin = id
            com.yanchi.music.core.auth.LoginSpecs.byId(id)?.let { openLogin(it) }
        }
    }
    var sourcesVersion by remember { mutableIntStateOf(0) }
    var playlistVersion by remember { mutableIntStateOf(0) }
    var queueOpen by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(PlayHistory.list(context)) }
    var mvHistory by remember { mutableStateOf(com.yanchi.music.data.local.MvHistory.list(context)) }

    fun push(overlay: Overlay) {
        overlays = overlays + overlay
    }

    fun pop() {
        val top = overlays.lastOrNull() ?: return
        overlays = overlays.dropLast(1)
        // 从登录页退出来，音源页要重读一次 cookie/开关状态
        if (top is Overlay.Login) sourcesVersion++
    }

    // 每次切到新歌就落一条历史，这个列表同时供发现页横滑和我的页统计用
    LaunchedEffect(state.current?.sourceId, state.current?.id) {
        val song = state.current ?: return@LaunchedEffect
        PlayHistory.add(context, song, state.queueKind)
        history = PlayHistory.list(context)
    }

    // 历史里没封面的条目（夸克分享包 / 电台 / 部分 CMS 站本来就不给图）在这里补一次：
    // 补到就写回，补不到就保持空，列表用占位图标顶住，不再出现纯黑方块。
    LaunchedEffect(history.size, history.take(10).joinToString("|") { "${it.id}:${it.coverUrl.orEmpty().take(24)}" }) {
        val blanks = history.filter { it.coverUrl.isNullOrBlank() }.take(8)
        if (blanks.isEmpty()) return@LaunchedEffect
        var changed = false
        blanks.forEach { s ->
            val cover = runCatching {
                com.yanchi.music.core.net.CoverResolver.resolve(context, s.title, s.artist)
            }.getOrNull()
            if (!cover.isNullOrBlank()) {
                PlayHistory.updateCover(context, s.sourceId, s.id, cover)
                changed = true
            }
        }
        if (changed) history = PlayHistory.list(context)
    }

    // 切到「音乐」页且播放台是空的：自动铺一份热歌榜开播，不用用户先去搜一首。
    // hotStatus 的判断在 ViewModel 里，这里只管「进页就试一次」。
    LaunchedEffect(tab, state.current?.id) {
        if (tab == AppTab.Music && state.current == null) onEnsureHotQueue()
    }

    // 返回键只认两件事：覆盖层有没有东西，搜索页开没开。播放页与队列自己截住返回。
    BackHandler(enabled = overlays.isNotEmpty() || searchOpen || state.albumDetail != null || state.albumLoading || state.artistDetail != null || state.artistLoading) {
        when {
            overlays.isNotEmpty() -> pop()
            state.albumDetail != null || state.albumLoading -> onCloseAlbum
            state.artistDetail != null || state.artistLoading -> onCloseArtist()
            else -> searchOpen = false
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 隐藏 WebView 的挂载点：1dp、透明、挪到屏幕外。必须 attach 到窗口里，页面上的 JS 才会跑。
        // 懒人听书现签音频直链、抖音现签 a_bogus 都靠它，见 core/bridge/HiddenWeb.kt
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.FrameLayout(ctx).also { com.yanchi.music.core.bridge.HiddenWeb.bind(it) }
            },
            modifier = Modifier
                .size(androidx.compose.ui.unit.Dp(1f))
                .graphicsLayer { alpha = 0f }
                .offset(x = androidx.compose.ui.unit.Dp(-2000f), y = androidx.compose.ui.unit.Dp(-2000f)),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    // 专辑页压在搜索页之上：点专辑卡后整屏进来，返回就退回搜索页
                    state.albumLoading || state.albumDetail != null -> AlbumDetailScreen(
                        state = state,
                        onPlay = { song ->
                            val d = state.albumDetail
                            if (d != null) onPlayFrom(d.songs, song, d.name, d.coverUrl) else onPlay(song)
                        },
                        onPlayAll = {
                            state.albumDetail?.let { onPlayAll(it.songs, it.name, it.coverUrl) }
                        },
                        onShuffleAll = {
                            state.albumDetail?.let { onShuffleAll(it.songs, it.name, it.coverUrl) }
                        },
                        onToggleFavorite = { onToggleFavorite(it) },
                        onBack = onCloseAlbum,
                    )

                    // 音乐人页：和专辑页同级，压在搜索页之上
                    state.artistLoading || state.artistDetail != null -> ArtistScreen(
                        detail = state.artistDetail,
                        loading = state.artistLoading,
                        currentKey = state.current?.let { it.sourceId + "|" + it.id },
                        favorites = state.favorites,
                        onPlay = { song ->
                            val d = state.artistDetail
                            if (d != null) onPlayFrom(d.songs, song, d.name, d.coverUrl) else onPlay(song)
                        },
                        onPlayAll = {
                            state.artistDetail?.let { onPlayAll(it.songs, it.name, it.coverUrl) }
                        },
                        onShuffleAll = {
                            state.artistDetail?.let { onShuffleAll(it.songs, it.name, it.coverUrl) }
                        },
                        onToggleFavorite = { song -> onToggleFavorite(song) },
                        onPlayNext = onPlayNext,
                        onOpenAlbum = onOpenAlbum,
                        onBack = onCloseArtist,
                    )

                    searchOpen -> SearchScreen(
                        state = state,
                        onQueryChange = onQueryChange,
                        onSearch = onSearch,
                        onPlay = onPlay,
                        onBack = { searchOpen = false },
                        onPlayNext = onPlayNext,
                        onToggleFavorite = { onToggleFavorite(it) },
                        onLoadMore = onLoadMore,
                        onBookMode = onBookMode,
                        onRadioMode = onRadioMode,
                        onOpenArtist = onOpenArtist,
                        onOpenAlbum = onOpenAlbum,
                        onMvMode = onMvMode,
                        onVideoMode = onVideoMode,
                        onOpenMv = { mv ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMv(mv)
                        },
                    )

                    tab == AppTab.Video -> VideoScreen(
                        video = state.discoverVideo,
                        loading = state.discoverLoading,
                        error = state.discoverError,
                        onOpen = { mv ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMv(mv)
                        },
                        onLoad = onLoadVideo,
                        onLoadMore = onLoadMoreVideo,
                        streams = state.videoStreams,
                        onNeedStream = onNeedVideoStream,
                        streamsError = state.videoStreamErrors,
                        onRetryStream = onRetryVideoStream,
                        onStreamBroken = onVideoStreamBroken,
                    )

                    tab == AppTab.Discover -> DiscoverScreen(
                        history = history,
                        onOpenSearch = {
                            onResetSearch()
                            searchOpen = true
                        },
                        onPickWord = { word ->
                            onResetSearch()
                            onQueryChange(word)
                            onSearch()
                            searchOpen = true
                        },
                        onPlay = onPlay,
                        tab = state.discoverTab,
                        mv = state.discoverMv,
                        mvCat = state.discoverMvCat,
                        mvCats = com.yanchi.music.data.source.bilibili.BilibiliSource.MV_CATS,
                        bookCat = state.discoverBookCat,
                        bookCats = com.yanchi.music.data.source.qingting.QingtingSource.BOOK_CATS,
                        bookModules = state.discoverBookModules,
                        hosts = state.discoverHosts,
                        radios = state.discoverRadios,
                        radioRegions = state.discoverRadioRegions,
                        radioRegion = state.discoverRadioRegion,
                        tabLoading = state.discoverLoading || state.discoverRefreshing,
                        tabHasMore = state.discoverHasMore,
                        tabError = state.discoverError,
                        onTab = onDiscoverTab,
                        onMvCat = onDiscoverMvCat,
                        onBookCat = onDiscoverBookCat,
                        onRadioRegion = onDiscoverRadioRegion,
                        onLoadMore = onDiscoverMore,
                        onOpenMv = { mv ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMv(mv)
                        },
                        onOpenAlbum = { hit ->
                            onMarkQueueKind(hit.kind)
                            onOpenAlbum(hit.id, hit.sourceId)
                        },
                    )

                    tab == AppTab.Music -> MusicScreen(
                        current = state.current,
                        queue = state.queue,
                        queueIndex = state.queueIndex,
                        qualityLabel = state.currentQuality?.label,
                        isPlaying = state.isPlaying,
                        positionMs = state.positionMs,
                        durationMs = state.durationMs,
                        onToggle = onToggle,
                        onExpand = {
                            com.yanchi.music.core.log.YLog.i("ui", "MusicScreen 封面 -> 展开播放页")
                            onExpand()
                        },
                        onPlayIndex = onPlayInQueue,
                        repeatMode = state.repeatMode,
                        onCycleRepeatMode = onCycleRepeatMode,
                        queueCover = state.queueCover,
                        queueTitle = state.queueTitle,
                        onNext = onNext,
                        onPrev = onPrev,
                        hotStatus = state.hotStatus,
                        onLoadHot = onLoadHot,
                    )

                    else -> MineScreen(
                        history = history,
                        onPlay = onPlay,
                        onOpenFavorites = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击我喜欢的音乐")
                            push(Overlay.Playlist("favorites"))
                        },
                        onOpenRecent = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击最近播放")
                            push(Overlay.Playlist("recent"))
                        },
                        onOpenDiscover = { tab = AppTab.Discover },
                        onOpenSettings = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击设置")
                            push(Overlay.Settings)
                        },
                        darkTheme = darkTheme,
                    )
                }
            }

            val current = state.current
            // 音乐 tab 在播时整页已经是播放器（封面/进度/播放列表都在），底下再压一条
            // 迷你条就是同一个歌重复两遍；搜索态仍要留，那是另一套内容区
            val showMiniPlayer = current != null &&
                !(tab == AppTab.Music && !searchOpen) &&
                !(tab == AppTab.Discover && !searchOpen) &&
                !(tab == AppTab.Mine && !searchOpen) &&
                !(tab == AppTab.Video && !searchOpen)
            // 搜索页也留一条迷你播放条：以前搜索态下没有进播放页的路，点了歌只能听不能看
            if (showMiniPlayer) {
                MiniPlayer(
                    song = current,
                    isPlaying = state.isPlaying,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    onToggle = onToggle,
                    onExpand = {
                        com.yanchi.music.core.log.YLog.i("ui", "MiniPlayer 展开播放页")
                        onExpand()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (!searchOpen) {
                BottomNav(
                    current = tab,
                    onSelect = { selected ->
                        tab = selected
                        // 点「音乐」时如果正在播放，直接进全屏播放页，和汽水一致
                        if (selected == AppTab.Music && state.current != null) onExpand()
                    },
                )
            }
        }

        // 覆盖层按栈顶渲染；同一时刻只画最上面那一层，底下的不参与命中测试
        val topOverlay = overlays.lastOrNull()
        when (topOverlay) {
            is Overlay.Login -> OverlaySurface(zIndex = 2.5f) {
                LoginWebViewScreen(
                    spec = topOverlay.spec,
                    onBack = { pop() },
                    onCaptured = { pop() },
                )
            }

            is Overlay.Sources -> OverlaySurface(zIndex = 2f) {
                SourcesScreen(
                    version = sourcesVersion,
                    onBack = { pop() },
                    onOpenLogin = { openLogin(it) },
                )
            }

            is Overlay.Settings -> OverlaySurface(
                zIndex = 2f,
                background = MaterialTheme.colorScheme.background,
            ) {
                SettingsScreen(
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    onBack = { pop() },
                    onOpenSources = { push(Overlay.Sources) },
                    onOpenLocal = {
                        onRefreshLocal()
                        push(Overlay.Local)
                    },
                    onOpenCache = { push(Overlay.Cache) },
                    onOpenLogs = {
                        com.yanchi.music.core.log.YLog.i("ui", "点击运行日志")
                        push(Overlay.Logs)
                    },
                    onClearHistory = {
                        PlayHistory.clear(context)
                        history = emptyList()
                    },
                )
            }

            is Overlay.Playlist -> if (topOverlay.kind == "recent") {
                OverlaySurface(zIndex = 2f, background = MaterialTheme.colorScheme.background) {
                    HistoryScreen(
                        entries = PlayHistory.entries(context),
                        mvs = mvHistory,
                        currentKey = state.current?.let { it.sourceId + "|" + it.id },
                        isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
                        onPlay = { song -> overlays = emptyList(); onPlay(song) },
                        onPlayFrom = { songs, song ->
                            overlays = emptyList()
                            onPlayFrom(songs, song, "历史", null)
                        },
                        onOpenMv = { mv -> overlays = emptyList(); onOpenMv(mv) },
                        onClear = {
                            PlayHistory.clear(context)
                            com.yanchi.music.data.local.MvHistory.clear(context)
                            history = emptyList()
                            mvHistory = emptyList()
                        },
                        onBack = { pop() },
                    )
                }
            } else {
                val kind = topOverlay.kind
                val list = remember(kind, playlistVersion) {
                    if (kind == "favorites") Favorites.songs() else history
                }
                OverlaySurface(
                    zIndex = 2f,
                    background = MaterialTheme.colorScheme.background,
                ) {
                    val plTitle = if (kind == "favorites") "我喜欢的音乐" else "最近播放"
                    val plCover = list.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                    PlaylistScreen(
                        title = plTitle,
                        songs = list,
                        currentKey = state.current?.let { it.sourceId + "|" + it.id },
                        isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
                        onPlay = { song ->
                            overlays = emptyList()
                            onPlay(song)
                        },
                        onPlayFrom = { songs, song ->
                            overlays = emptyList()
                            onPlayFrom(songs, song, plTitle, plCover)
                        },
                        onPlayAll = { songs ->
                            overlays = emptyList()
                            onPlayAll(songs, plTitle, plCover)
                        },
                        onShuffleAll = { songs ->
                            overlays = emptyList()
                            onShuffleAll(songs, plTitle, plCover)
                        },
                        onToggleFavorite = { onToggleFavorite(it); playlistVersion++ },
                        onBack = { pop() },
                    )
                }
            }

            is Overlay.Local -> OverlaySurface(
                zIndex = 2f,
                background = MaterialTheme.colorScheme.background,
            ) {
                LocalScreen(
                    songs = state.localSongs,
                    loading = state.localLoading,
                    permission = state.localPermission,
                    currentId = state.current?.id,
                    onPlayAt = onPlayLocalAt,
                    onRefresh = onRefreshLocal,
                    onRequestPermission = onRequestLocalPermission,
                    onBack = { pop() },
                )
            }

            is Overlay.Logs -> OverlaySurface(
                zIndex = 2f,
                background = MaterialTheme.colorScheme.background,
            ) {
                LogScreen(onBack = { pop() })
            }

            is Overlay.Cache -> OverlaySurface(
                zIndex = 2f,
                background = MaterialTheme.colorScheme.background,
            ) {
                CacheScreen(onBack = { pop() })
            }

            null -> Unit
        }

        // MV 视频页：不进覆盖层栈，它属于播放动作而不是页面导航 —— 关掉就回原来的列表
        state.playingMv?.let { mv ->
            BackHandler { onCloseMv() }
            Box(Modifier.fillMaxSize().zIndex(4f)) {
                MvPlayerScreen(
                    mv = mv,
                    url = if (state.mvUrl.isNullOrBlank()) null else state.mvUrl,
                    audioUrl = state.mvAudioUrl,
                    quality = state.mvQuality,
                    variants = state.mvVariants,
                    loading = state.mvLoading,
                    onClose = onCloseMv,
                    onPickQuality = onPickQuality,
                    onQualityFailed = onQualityFailed,
                    backgroundPlay = state.mvBackgroundPlay,
                    onToggleBackgroundPlay = onToggleBackgroundPlay,
                    onRetryPlay = { onRetryMv(mv) },
                )
            }
        }

        if (queueOpen) {
            BackHandler { queueOpen = false }
            OverlaySurface(zIndex = 3.5f) {
                QueueSheet(
                    queue = state.queue,
                    index = state.queueIndex,
                    isPlaying = state.isPlaying,
                    onPlayIndex = { i ->
                        queueOpen = false
                        onPlayInQueue(i)
                    },
                    onClose = { queueOpen = false },
                    dark = state.playerExpanded,
                )
            }
        }

        AnimatedVisibility(
            visible = state.playerExpanded && state.current != null,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.fillMaxSize().zIndex(3f),
        ) {
            val song = state.current
            if (song != null) {
                BackHandler { onCollapse() }
                PlayerScreen(
                    song = song,
                    index = state.queueIndex,
                    total = state.queue.size,
                    quality = state.currentQuality,
                    selectedQuality = state.quality,
                    isPlaying = state.isPlaying,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    onToggle = onToggle,
                    onNext = onNext,
                    onPrev = onPrev,
                    onSeek = onSeek,
                    onCollapse = onCollapse,
                    lyrics = state.lyrics,
                    lyricsLoading = state.lyricsLoading,
                    isFavorite = (song.sourceId + "|" + song.id) in state.favorites,
                    onToggleFavorite = { onToggleFavorite(song) },
                    onRotate = onRotate,
                    onOpenQueue = { queueOpen = true },
                    onSelectQuality = onSelectQuality,
                    repeatMode = state.repeatMode,
                    onCycleRepeatMode = onCycleRepeatMode,
                    queueCover = state.queueCover,
                    queueTitle = state.queueTitle,
                    hint = state.message,
                )
            }
        }
    }
}

/**
 * 覆盖层外壳：铺满、压住下层、把空白处的点击吃掉（否则点边角会透到下面的页面）。
 */
@Composable
private fun OverlaySurface(
    zIndex: Float,
    background: androidx.compose.ui.graphics.Color? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }
            .then(if (background != null) Modifier.background(background) else Modifier)
            .zIndex(zIndex),
    ) {
        content()
    }
}
