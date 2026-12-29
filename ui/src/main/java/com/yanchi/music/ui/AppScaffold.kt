package com.yanchi.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import com.yanchi.music.data.source.historyName
import com.yanchi.music.core.auth.LoginGate
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.data.local.PlayHistory
import kotlinx.coroutines.launch
import com.yanchi.music.ui.components.AppTab
import com.yanchi.music.ui.screens.VideoScreen

/**
 * 整体页面框架：发现 / 音乐 / 我的 三个 shell.tab + 搜索页 + 全屏播放页 + 覆盖层栈。
 * 页面层级按汽水移动版来：底部导航常驻，播放条压在导航之上，播放页整屏覆盖。
 */
@Composable
fun AppScaffold(
    state: UiState,
    /** 全部回调，一个对象传进来（见 [AppActions]） */
    actions: AppActions,
    /** 启动落点与调试直达（`am start --es yanting_tab video` 这一类） */
    launch: AppLaunch = AppLaunch(),
    /** 当前直播主力源 id（`PrimarySource.of(SourceSlot.LIVE)`），直播页就地切换用 */
    livePrimaryId: String = "",
    /** 上次视频流停在第几条 */
    videoStartPage: Int = 0,
    darkTheme: Boolean = true,
    /** 当前 Activity 是否在系统画中画小窗（MainActivity 的 onPictureInPictureModeChanged 写入） */
    inPip: Boolean = false,
) {
    val context = LocalContext.current
    // 骨架状态：哪一栏、搜索页、覆盖层栈、几个共享计数（见 AppShell）
    val shell = rememberSaveable(saver = AppShell.Saver) { AppShell(launch.tab, launch.searchOpen) }

    /**
     * 视频流「该不该出声」由整个页面的可见性裁决，而不是靠 `VideoScreen` 的 dispose 单点：
     * 切 shell.tab 时它确实会 dispose，但旧逻辑用 `isPlaying()` 判断，播放器卡在缓冲时是 false，
     * 于是漏停、页面走了声音还留着（念澄 2026-12-15 真机日志：切到「我的」前 1 秒 isPlaying=true，
     * 切走后没有任何暂停记录）。实例归属（owner）由 VideoEngine 管，这里只管可见性。
     */
    val feedVisible = shell.tab == AppTab.Video && !shell.searchOpen &&
        state.artistDetail == null && state.playingMv == null
    LaunchedEffect(feedVisible) {
        if (feedVisible) {
            com.yanchi.music.ui.video.FeedGate.back("视频页可见")
        } else {
            com.yanchi.music.ui.video.FeedGate.leave("视频页不可见（tab/搜索/歌手/全屏）")
        }
    }

    val loginScope = rememberCoroutineScope()

    /**
     * 打开登录入口：先探一次「账号还在不在」。
     * 懒人这类站的登录页不自带跳转，登录着也永远停在表单上 —— 由这里决定开首页还是开登录页。
     */
    fun openLogin(spec: LoginSpec) {
        loginScope.launch {
            val resolved = LoginGate.resolve(context, spec)
            shell.overlays = shell.overlays + Overlay.Login(resolved)
        }
    }

    // 调试直达登录页：启动和 onNewIntent 都能触发，同一个 id 只推一次
    var openedDirectLogin by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(launch.login) {
        val id = launch.login
        runCatching {
            java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "direct.txt").writeText(
                "launch.login=" + id + " specFound=" +
                    (id != null && com.yanchi.music.core.auth.LoginSpecs.byId(id) != null) +
                    " every=" + com.yanchi.music.core.auth.LoginSpecs.every.map { it.sourceId },
            )
        }
        if (id != null && id != openedDirectLogin) {
            openedDirectLogin = id
            com.yanchi.music.core.auth.LoginSpecs.byId(id)?.let { openLogin(it) }
        }
    }
    // 调试直达 UP 主页：同一个 mid 只推一次（和登录直达同一套写法）
    var openedDirectSpace by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(launch.space) {
        val mid = launch.space
        if (mid != null && mid > 0L && mid != openedDirectSpace) {
            openedDirectSpace = mid
            shell.overlays = shell.overlays + Overlay.AuthorSpace(mid, "")
        }
    }
    LaunchedEffect(launch.douyinSpace) {
        val sec = launch.douyinSpace?.trim().orEmpty()
        if (sec.isNotEmpty()) shell.overlays = shell.overlays + Overlay.AuthorSpace(0L, "", sec)
    }
    // 调试直达某条视频：同一个 bvid 只触发一次
    var openedDirectMv by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(launch.mvBvid, launch.mvStartMs) {
        val bv = launch.mvBvid?.trim().orEmpty()
        if (bv.isNotEmpty() && bv != openedDirectMv) {
            openedDirectMv = bv
            actions.onOpenMvByBvid(bv, launch.mvStartMs)
        }
    }
    var history by remember { mutableStateOf(PlayHistory.list(context)) }
    var mvHistory by remember { mutableStateOf(com.yanchi.music.data.local.MvHistory.list(context)) }

    /**
     * 提示里带的页面跳转：由界面层翻译成真正的导航。
     * 提示的构造方（PlaybackController / 各 Controller）拿不到导航能力，
     * 所以只写「想跳去哪」（[com.yanchi.music.ui.NoticeRoute]），到这一层才落地。
     */
    fun openNoticeRoute(route: com.yanchi.music.ui.NoticeRoute) {
        when (route) {
            com.yanchi.music.ui.NoticeRoute.Player -> actions.onExpand()
            is com.yanchi.music.ui.NoticeRoute.Tab -> {
                // 切栏就把搜索页和覆盖层收掉：用户点「查看」是要看那一栏，不是要看上一层的页面
                shell.searchOpen = false
                shell.overlays = emptyList()
                shell.tab = route.tab
            }
            is com.yanchi.music.ui.NoticeRoute.Page -> {
                shell.searchOpen = false
                shell.push(route.overlay)
            }
        }
    }

    // 每次切到新歌就落一条历史，这个列表同时供发现页横滑和我的页统计用
    LaunchedEffect(state.current?.sourceId, state.current?.id) {
        val song = state.current ?: return@LaunchedEffect
        PlayHistory.add(context, song, state.queueKind.historyName())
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
    LaunchedEffect(shell.tab, state.current?.id) {
        if (shell.tab == AppTab.Music && state.current == null) actions.onEnsureHotQueue()
        // 第一次进直播页铺一屏推荐；已有内容就不动（切 tab 回来不打断正在看的那屏）
        if (shell.tab == AppTab.Live && state.liveRooms.isEmpty() && !state.liveLoading) actions.onLoadLive(false)
        // 分区树是进页才拉（一次就够，源没变树不会变）
        if (shell.tab == AppTab.Live && state.liveAreas.isEmpty()) actions.onLoadLiveAreas()
    }

    // 返回键只认两件事：覆盖层有没有东西，搜索页开没开。播放页与队列自己截住返回。
    BackHandler(enabled = shell.overlays.isNotEmpty() || shell.searchOpen || state.albumDetail != null || state.albumLoading || state.artistDetail != null || state.artistLoading) {
        when {
            shell.overlays.isNotEmpty() -> shell.pop()
            state.albumDetail != null || state.albumLoading -> actions.onCloseAlbum
            state.artistDetail != null || state.artistLoading -> actions.onCloseArtist()
            else -> shell.searchOpen = false
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 隐藏 WebView 的挂载点：1dp、透明、挪到屏幕外。必须 attach 到窗口里，页面上的 JS 才会跑。
        // 懒人听书现签音频直链、抖音现签 a_bogus 都靠它，见 core/bridge/HiddenShell.kt
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.FrameLayout(ctx).also { com.yanchi.music.core.bridge.HiddenShell.bind(it) }
            },
            // 一定要真实尺寸：给 1dp 的话 WebView 视口只有 2px，抖音会把这种环境判定为异常，
            // 直接降级成验证码页（实测可见的验证窗不弹验证、隐藏的这个一进去就 nocaptcha）。
            // 所以铺满屏幕再整块挪到屏幕外，用户看不见，但页面测到的 innerWidth/innerHeight 是真的。
            modifier = Modifier
                .fillMaxSize()
                .offset(x = androidx.compose.ui.unit.Dp(3000f)),
        )
        // 启动后预热一次源层（现在是把抖音常驻签名页开起来）。
        // 等 1.8 秒再动：别和首屏渲染、启动期的源注册抢内存和主线程。
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1_800)
            com.yanchi.music.data.source.Preheat.start()
        }
        AppContent(
            state = state,
            actions = actions,
            shell = shell,
            history = history,
            onMvHistory = { mvHistory = it },
            darkTheme = darkTheme,
            livePrimaryId = livePrimaryId,
            videoStartPage = videoStartPage,
        )

        AppOverlays(
            state = state,
            actions = actions,
            shell = shell,
            history = history,
            mvHistory = mvHistory,
            onHistory = { history = it },
            onMvHistory = { mvHistory = it },
            onOpenLogin = { openLogin(it) },
            darkTheme = darkTheme,
            inPip = inPip,
        )

        // 全局提示：浮在状态栏下面的小卡片，任何页面都在最上层（含 MV 全屏、直播间、登录页）。
        // 以前它挂在内容 Column 里、压在迷你播放条上方，视频流/直播间没有迷你条就错位。
        com.yanchi.music.ui.components.NoticeBar(
            notice = state.notice,
            modifier = Modifier.align(Alignment.TopCenter).zIndex(6f),
            onRoute = { route -> openNoticeRoute(route) },
        )

        AppPlayerLayers(state = state, actions = actions, shell = shell, inPip = inPip)
    }
}


/** 视频流页与 MV 播放页要的是同一份「视频社交状态」，以前两处各手写 35 行 */
internal fun UiState.mvSocialUi(): com.yanchi.music.ui.screens.mv.MvSocialUi =
    com.yanchi.music.ui.screens.mv.MvSocialUi(
        danmaku = mvDanmaku,
        danmakuFor = mvDanmakuFor,
        commentsFor = mvCommentsFor,
        comments = mvComments,
        commentsLoading = mvCommentsLoading,
        commentsError = commentsError,
        commentCount = mvCommentCount,
        commentsOpen = commentsOpen,
        commentsMore = mvCommentsMore,
        commentsHasMore = !mvCommentsEnd,
        replies = mvReplies,
        repliesLoading = mvRepliesLoading,
        emoteRev = emoteRev,
        danmakuOn = danmakuOn,
        danmakuOpacity = danmakuOpacity,
        danmakuArea = danmakuArea,
        danmakuSize = danmakuSize,
        danmakuSpeed = danmakuSpeed,
        timerMin = mvTimerMin,
        autoNext = mvAutoNext,
        repeat = mvRepeat,
        pauseAtEnd = mvPauseAtEnd,
        bgAudio = mvBgAudio,
        smallWindow = mvSmallWindow,
        autoRotate = mvAutoRotate,
        platform = mvPlatform,
        canWriteComments = commentsCanWrite,
        canPostImages = commentsCanPostImages,
        commentsNeedPage = commentsNeedPage,
        commentSending = mvCommentsSending,
        commentLiked = mvCommentLiked,
        replyRoot = mvReplyRoot,
        replyToName = mvReplyToName,
    )

/**
 * 视频流页与 MV 播放页共用的回调束。
 *
 * 两处只有「自动连播」相关两项不同：播放页有下一条可连（[autoNext]），视频流页没有，
 * 传 null 就保持默认的空实现。
 */
internal fun mvSocialActions(
    a: AppActions,
    autoNext: (() -> Unit)? = null,
    onOpenUser: (com.yanchi.music.data.model.VideoComment) -> Unit,
): com.yanchi.music.ui.screens.mv.MvSocialActions {
    val base = com.yanchi.music.ui.screens.mv.MvSocialActions(
        onOpenComments = a.onOpenComments,
        onCloseComments = a.onCloseComments,
        onLoadMoreComments = a.onLoadMoreComments,
        onRetryComments = a.onRetryComments,
        onLoadReplies = a.onLoadReplies,
        onCollapseReplies = a.onCollapseReplies,
        onLikeComment = a.onLikeComment,
        onReplyComment = a.onReplyComment,
        onCancelReply = a.onCancelReply,
        onSubmitComment = a.onSubmitComment,
        onOpenUser = onOpenUser,
        onToggleDanmaku = a.onToggleDanmaku,
        onDanmakuOpacity = a.onDanmakuOpacity,
        onDanmakuArea = a.onDanmakuArea,
        onDanmakuSize = a.onDanmakuSize,
        onDanmakuSpeed = a.onDanmakuSpeed,
        onTimer = a.onVideoTimer,
        onEndAction = a.onEndAction,
        onBgAudio = a.onToggleBgAudio,
        onAutoRotate = a.onAutoRotate,
    )
    return if (autoNext == null) base else base.copy(onAutoNext = autoNext, onTimerUp = { a.onVideoTimer(0) })
}
