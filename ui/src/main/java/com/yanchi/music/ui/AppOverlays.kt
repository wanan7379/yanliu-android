package com.yanchi.music.ui

import com.yanchi.music.data.model.Song
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.zIndex
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.PlayHistory
import com.yanchi.music.ui.screens.CacheScreen
import com.yanchi.music.ui.screens.DouyinVerifyScreen
import com.yanchi.music.ui.screens.HistoryScreen
import com.yanchi.music.ui.screens.LiveRoomScreen
import com.yanchi.music.ui.screens.LocalScreen
import com.yanchi.music.ui.screens.LogScreen
import com.yanchi.music.ui.screens.AuthorSpaceScreen
import com.yanchi.music.ui.screens.LoginWebViewScreen
import com.yanchi.music.ui.screens.PlaylistScreen
import com.yanchi.music.ui.screens.SettingsScreen
import com.yanchi.music.ui.screens.SourcesScreen
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * 覆盖层栈：同一时刻只画栈顶那一层，叠层顺序与返回键都只由 [AppShell.overlays] 决定。
 */
@Composable
internal fun AppOverlays(
    state: UiState,
    actions: AppActions,
    shell: AppShell,
    history: List<Song>,
    mvHistory: List<com.yanchi.music.data.model.MvItem>,
    onHistory: (List<Song>) -> Unit,
    onMvHistory: (List<com.yanchi.music.data.model.MvItem>) -> Unit,
    onOpenLogin: (com.yanchi.music.core.auth.LoginSpec) -> Unit,
    darkTheme: Boolean,
    inPip: Boolean,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 覆盖层按栈顶渲染；同一时刻只画最上面那一层，底下的不参与命中测试
    val topOverlay = shell.overlays.lastOrNull()
    when (topOverlay) {
        is Overlay.Login -> OverlaySurface(zIndex = 2.5f) {
            LoginWebViewScreen(
                spec = topOverlay.spec,
                onBack = { shell.pop() },
                onCaptured = { shell.pop() },
            )
        }

        is Overlay.LiveRoom -> OverlaySurface(zIndex = 2.6f) {
            val followKey = "${topOverlay.room.sourceId}:${topOverlay.room.id}"
            LiveRoomScreen(
                room = topOverlay.room,
                onClose = { shell.pop() },
                followed = followKey in state.liveFollowKeys,
                onToggleFollow = { actions.onToggleLiveFollow(topOverlay.room) },
                inPip = inPip,
            )
        }

        is Overlay.AuthorSpace -> OverlaySurface(zIndex = 2f) {
            AuthorSpaceScreen(
                mid = topOverlay.mid,
                name = topOverlay.name,
                douyinSecUid = topOverlay.secUid.ifBlank { null },
                onBack = { shell.pop() },
                onOpenMv = { mv -> actions.onOpenMv(mv) },
            )
        }

        is Overlay.Sources -> OverlaySurface(zIndex = 2f) {
            SourcesScreen(
                version = shell.sourcesVersion,
                onBack = { shell.pop() },
                onOpenLogin = onOpenLogin,
            )
        }

        is Overlay.Settings -> OverlaySurface(
            zIndex = 2f,
            background = MaterialTheme.colorScheme.background,
        ) {
            SettingsScreen(
                darkTheme = darkTheme,
                onToggleTheme = actions.onToggleTheme,
                onBack = { shell.pop() },
                onOpenSources = { shell.push(Overlay.Sources) },
                onOpenLocal = {
                    actions.onRefreshLocal()
                    shell.push(Overlay.Local)
                },
                onOpenCache = { shell.push(Overlay.Cache) },
                onOpenLogs = {
                    com.yanchi.music.core.log.YLog.i("ui", "点击运行日志")
                    shell.push(Overlay.Logs)
                },
                onOpenDouyinVerify = { shell.push(Overlay.DouyinVerify) },
                onClearHistory = {
                    PlayHistory.clear(context)
                    onHistory(emptyList())
                },
                videoBgAudio = state.mvBgAudio,
                videoAutoNext = state.mvAutoNext,
                videoPauseAtEnd = state.mvPauseAtEnd,
                videoAutoRotate = state.mvAutoRotate,
                videoTimerMin = state.mvTimerMin,
                onVideoBgAudio = { actions.onToggleBgAudio() },
                onVideoEndAction = { n, r, p -> actions.onEndAction(n, r, p) },
                onVideoAutoRotate = { actions.onAutoRotate(it) },
                onVideoTimer = { actions.onVideoTimer(it) },
            )
        }

        is Overlay.Playlist -> if (topOverlay.kind == "recent") {
            OverlaySurface(zIndex = 2f, background = MaterialTheme.colorScheme.background) {
                HistoryScreen(
                    entries = PlayHistory.entries(context),
                    mvs = mvHistory,
                    currentKey = state.current?.let { it.sourceId + "|" + it.id },
                    isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
                    onPlay = { song -> shell.overlays = emptyList(); actions.onPlay(song) },
                    onPlayFrom = { songs, song ->
                        shell.overlays = emptyList()
                        actions.onPlayFrom(songs, song, "历史", null)
                    },
                    onOpenMv = { mv, ms ->
                        shell.overlays = emptyList()
                        com.yanchi.music.data.local.MvHistory.add(context, mv)
                        onMvHistory(com.yanchi.music.data.local.MvHistory.list(context))
                        // 看过一段才值得问；没进度的直接从 0 放，别拿弹窗烦人
                        if (ms > 5_000) shell.resumeCandidate = mv to ms else actions.onOpenMvAt(mv, 0L)
                    },
                    startPosOf = { mv -> actions.onVideoStartPos(mv.id) },
                    onClear = {
                        PlayHistory.clear(context)
                        com.yanchi.music.data.local.MvHistory.clear(context)
                        onHistory(emptyList())
                        onMvHistory(emptyList())
                    },
                    onBack = { shell.pop() },
                )
            }
        } else {
            val kind = topOverlay.kind
            val plId = kind.removePrefix("pl:").takeIf { kind.startsWith("pl:") }
            val userList = remember(kind, shell.playlistVersion) {
                plId?.let { com.yanchi.music.data.local.PlaylistStore.get(context, it) }.let { pl ->
                    pl
                }
            }
            val list = remember(kind, shell.playlistVersion) {
                when {
                    kind == "favorites" -> Favorites.songs()
                    plId != null -> userList?.songs.orEmpty()
                    else -> history
                }
            }
            OverlaySurface(
                zIndex = 2f,
                background = MaterialTheme.colorScheme.background,
            ) {
                val plTitle = when {
                    kind == "favorites" -> "我喜欢的音乐"
                    plId != null -> userList?.name ?: "歌单"
                    else -> "最近播放"
                }
                val plCover = list.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                PlaylistScreen(
                    title = plTitle,
                    songs = list,
                    currentKey = state.current?.let { it.sourceId + "|" + it.id },
                    isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
                    onPlay = { song ->
                        shell.overlays = emptyList()
                        actions.onPlay(song)
                    },
                    onPlayFrom = { songs, song ->
                        shell.overlays = emptyList()
                        actions.onPlayFrom(songs, song, plTitle, plCover)
                    },
                    onPlayAll = { songs ->
                        shell.overlays = emptyList()
                        actions.onPlayAll(songs, plTitle, plCover)
                    },
                    onShuffleAll = { songs ->
                        shell.overlays = emptyList()
                        actions.onShuffleAll(songs, plTitle, plCover)
                    },
                    onToggleFavorite = { actions.onToggleFavorite(it); shell.playlistVersion++ },
                    onBack = { shell.pop() },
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
                onPlayAt = actions.onPlayLocalAt,
                onRefresh = actions.onRefreshLocal,
                onRequestPermission = actions.onRequestLocalPermission,
                onBack = { shell.pop() },
            )
        }

        is Overlay.DouyinVerify -> OverlaySurface(zIndex = 2.2f) {
            DouyinVerifyScreen(onClose = { shell.pop() })
        }

        is Overlay.Logs -> OverlaySurface(
            zIndex = 2f,
            background = MaterialTheme.colorScheme.background,
        ) {
            LogScreen(onBack = { shell.pop() })
        }

        is Overlay.Cache -> OverlaySurface(
            zIndex = 2f,
            background = MaterialTheme.colorScheme.background,
        ) {
            CacheScreen(onBack = { shell.pop() })
        }

        null -> Unit
    }
}

/**
 * 覆盖层外壳：铺满、压住下层、把空白处的点击吃掉（否则点边角会透到下面的页面）。
 */
@Composable
internal fun OverlaySurface(
    zIndex: Float,
    background: androidx.compose.ui.graphics.Color? = null,
    content: @Composable () -> Unit,
) {
    // 弹层统一进场：淡入 + 轻微上滑。以前是一下子整页盖上来，视觉上很"跳"
    val shown = androidx.compose.runtime.remember {
        androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true }
    }
    androidx.compose.animation.AnimatedVisibility(
        visibleState = shown,
        enter = androidx.compose.animation.fadeIn(
            androidx.compose.animation.core.tween(180)
        ) + androidx.compose.animation.slideInVertically(
            animationSpec = androidx.compose.animation.core.tween(220),
            initialOffsetY = { it / 14 },
        ),
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }
            .then(if (background != null) Modifier.background(background) else Modifier)
            .zIndex(zIndex),
    ) {
        content()
    }
}
