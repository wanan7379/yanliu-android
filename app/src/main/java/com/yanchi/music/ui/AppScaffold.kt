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
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.PlayHistory
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.AppTab
import com.yanchi.music.ui.components.BottomNav
import com.yanchi.music.ui.components.MiniPlayer
import com.yanchi.music.ui.screens.DiscoverScreen
import com.yanchi.music.ui.screens.LogScreen
import com.yanchi.music.ui.screens.LocalScreen
import com.yanchi.music.ui.screens.LoginWebViewScreen
import com.yanchi.music.ui.screens.MineScreen
import com.yanchi.music.ui.screens.MusicScreen
import com.yanchi.music.ui.screens.PlayerScreen
import com.yanchi.music.ui.screens.PlaylistScreen
import com.yanchi.music.ui.screens.CacheScreen
import com.yanchi.music.ui.screens.QueueSheet
import com.yanchi.music.ui.screens.SearchScreen
import com.yanchi.music.ui.screens.SourcesScreen

/**
 * 整体页面框架：发现 / 音乐 / 我的 三个 tab + 搜索页 + 全屏播放页。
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
    darkTheme: Boolean = true,
    onToggleTheme: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(AppTab.Discover) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var sourcesOpen by rememberSaveable { mutableStateOf(false) }
    var logsOpen by rememberSaveable { mutableStateOf(false) }
    var cacheOpen by rememberSaveable { mutableStateOf(false) }
    var localOpen by rememberSaveable { mutableStateOf(false) }
    var loginSpec by remember { mutableStateOf<LoginSpec?>(null) }
    var sourcesVersion by remember { mutableIntStateOf(0) }
    var playlistOpen by remember { mutableStateOf<String?>(null) }
    var playlistVersion by remember { mutableIntStateOf(0) }
    var queueOpen by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(PlayHistory.list(context)) }

    // 每次切到新歌就落一条历史，这个列表同时供发现页横滑和我的页统计用
    LaunchedEffect(state.current?.sourceId, state.current?.id) {
        val song = state.current ?: return@LaunchedEffect
        PlayHistory.add(context, song)
        history = PlayHistory.list(context)
    }

    // 搜索页是覆盖式页面，返回键必须先退搜索页，而不是直接退 App
    BackHandler(enabled = searchOpen) { searchOpen = false }
    BackHandler(enabled = loginSpec != null) { loginSpec = null; sourcesVersion++ }
    BackHandler(enabled = sourcesOpen && loginSpec == null) { sourcesOpen = false }
    BackHandler(enabled = logsOpen) { logsOpen = false }
    BackHandler(enabled = cacheOpen) { cacheOpen = false }
    BackHandler(enabled = localOpen) { localOpen = false }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    searchOpen -> SearchScreen(
                        state = state,
                        onQueryChange = onQueryChange,
                        onSearch = onSearch,
                        onPlay = onPlay,
                        onBack = { searchOpen = false },
                        onPlayNext = onPlayNext,
                        onToggleFavorite = { onToggleFavorite(it) },
                    )

                    tab == AppTab.Discover -> DiscoverScreen(
                        history = history,
                        onOpenSearch = { searchOpen = true },
                        onPickWord = { word ->
                            onQueryChange(word)
                            onSearch()
                            searchOpen = true
                        },
                        onPlay = onPlay,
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
                        onNext = onNext,
                        onPrev = onPrev,
                    )

                    else -> MineScreen(
                        history = history,
                        onPlay = onPlay,
                        onOpenSources = { sourcesOpen = true },
                        onOpenLogs = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击运行日志")
                            logsOpen = true
                        },
                        onOpenCache = { cacheOpen = true },
                        onOpenLocal = {
                            localOpen = true
                            onRefreshLocal()
                        },
                        onOpenFavorites = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击我喜欢的音乐")
                            playlistOpen = "favorites"
                        },
                        onOpenRecent = {
                            com.yanchi.music.core.log.YLog.i("ui", "点击最近播放")
                            playlistOpen = "recent"
                        },
                        onOpenDiscover = { tab = AppTab.Discover },
                        onClearHistory = {
                            PlayHistory.clear(context)
                            history = emptyList()
                        },
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                    )
                }
            }

            val current = state.current
            // 搜索页也留一条迷你播放条：以前搜索态下没有进播放页的路，点了歌只能听不能看
            if (current != null) {
                MiniPlayer(
                    song = current,
                    isPlaying = state.isPlaying,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    onToggle = onToggle,
                    onExpand = {
                        com.yanchi.music.core.log.YLog.i("ui", "MusicScreen 封面 -> 展开播放页")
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

        // 音源中心与内嵌登录页做成覆盖层，进来就压住主页面
        if (loginSpec != null) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.zIndex(2.5f)) {
                LoginWebViewScreen(
                    spec = loginSpec!!,
                    onBack = { loginSpec = null; sourcesVersion++ },
                    onCaptured = { loginSpec = null; sourcesVersion++ },
                )
            }
        } else if (sourcesOpen) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.zIndex(2f)) {
                SourcesScreen(
                    version = sourcesVersion,
                    onBack = { sourcesOpen = false },
                    onOpenLogin = { loginSpec = it },
                )
            }
        }

        if (playlistOpen != null) {
            val kind = playlistOpen!!
            val list = remember(kind, playlistVersion) {
                if (kind == "favorites") Favorites.songs() else history
            }
            BackHandler { playlistOpen = null }
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.background(MaterialTheme.colorScheme.background).zIndex(2f)) {
                PlaylistScreen(
                    title = if (kind == "favorites") "我喜欢的音乐" else "最近播放",
                    songs = list,
                    currentKey = state.current?.let { it.sourceId + "|" + it.id },
                    isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
                    onPlay = { song ->
                        playlistOpen = null
                        onPlay(song)
                    },
                    onToggleFavorite = { onToggleFavorite(it); playlistVersion++ },
                    onBack = { playlistOpen = null },
                )
            }
        }

        if (localOpen) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.background(MaterialTheme.colorScheme.background).zIndex(2f)) {
                LocalScreen(
                    songs = state.localSongs,
                    loading = state.localLoading,
                    permission = state.localPermission,
                    currentId = state.current?.id,
                    onPlayAt = onPlayLocalAt,
                    onRefresh = onRefreshLocal,
                    onRequestPermission = onRequestLocalPermission,
                    onBack = { localOpen = false },
                )
            }
        }

        if (logsOpen) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.background(MaterialTheme.colorScheme.background).zIndex(2f)) {
                LogScreen(onBack = { logsOpen = false })
            }
        }

        if (cacheOpen) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.background(MaterialTheme.colorScheme.background).zIndex(2f)) {
                CacheScreen(onBack = { cacheOpen = false })
            }
        }

        if (queueOpen) {
            BackHandler { queueOpen = false }
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }.zIndex(3.5f)) {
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
                )
            }
        }
    }
}
