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
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import com.yanchi.music.data.source.historyName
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
import com.yanchi.music.ui.screens.DouyinVerifyScreen
import com.yanchi.music.ui.screens.HistoryScreen
import com.yanchi.music.ui.screens.LiveScreen
import com.yanchi.music.ui.screens.LiveRoomScreen
import com.yanchi.music.ui.screens.LocalScreen
import com.yanchi.music.ui.screens.LogScreen
import com.yanchi.music.ui.screens.AuthorSpaceScreen
import com.yanchi.music.ui.screens.LoginWebViewScreen
import com.yanchi.music.ui.screens.MineScreen
import com.yanchi.music.ui.screens.MvPlayerScreen
import com.yanchi.music.ui.screens.MusicScreen
import com.yanchi.music.ui.screens.player.PlayerScreen
import com.yanchi.music.ui.screens.PlaylistScreen
import com.yanchi.music.ui.screens.QueueSheet
import com.yanchi.music.ui.screens.AlbumDetailScreen
import com.yanchi.music.ui.screens.ArtistScreen
import com.yanchi.music.ui.screens.search.SearchScreen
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
    data object DouyinVerify : Overlay
    /** 作者主页：B 站给 mid，抖音给 sec_uid（`douyin.com/user/{sec_uid}`） */
    data class AuthorSpace(val mid: Long, val name: String, val secUid: String = "") : Overlay
    /** 直播间（全屏，走在覆盖层栈里，返回就是退出） */
    data class LiveRoom(val room: com.yanchi.music.data.model.LiveRoom) : Overlay
}

/**
 * 整体页面框架：发现 / 音乐 / 我的 三个 tab + 搜索页 + 全屏播放页 + 覆盖层栈。
 * 页面层级按汽水移动版来：底部导航常驻，播放条压在导航之上，播放页整屏覆盖。
 */
@Composable
fun AppScaffold(
    state: UiState,
    // 启动落在哪一栏：默认音乐。调试可用 am start --es yanting_tab video 直接落到视频流，
    // 这台 ATD 模拟器上的触摸注入经常整场失效，靠它才验得了视频页
    initialTab: AppTab = AppTab.Music,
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
    onSelectMode: (com.yanchi.music.ui.SearchMode) -> Unit = {},
    onLoadVideo: () -> Unit = {},
    onPlayMode: (String) -> Unit = {},
    onVideoStartPos: (String) -> Long = { 0L },
    onSaveVideoPos: (String, Long) -> Unit = { _, _ -> },
    videoStartPage: Int = 0,
    onSaveVideoPage: (Int) -> Unit = {},
    onLoadMoreVideo: () -> Unit = {},
    onLoadMoreSearchMv: () -> Unit = {},
    /** 视频流按关键词拉 */
    /** 设置页保存视频流关键词 */
    onOpenMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 切分 P：同一条视频换另一段（cid 变了就要重新取流，位置从 0 开始） */
    onOpenMvPage: (com.yanchi.music.data.model.MvItem, Long, Int) -> Unit = { _, _, _ -> },
    /** 带播放位置打开 MV（视频流点全屏时用，0 就是从头放） */
    onOpenMvAt: (com.yanchi.music.data.model.MvItem, Long) -> Unit = { mv, _ -> onOpenMv(mv) },
    /** 关掉 MV 视频页 */
    onCloseMv: () -> Unit = {},
    onPickQuality: (com.yanchi.music.data.model.MvVariant) -> Unit = {},
    onNeedVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onNeedVideoSocial: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onRetryVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    onVideoStreamBroken: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 视频流起不来时换节点 */
    onFailoverVideoStream: (com.yanchi.music.data.model.MvItem) -> Boolean = { false },
    /** 播放页起不来时换节点 */
    onFailoverMvPlayback: () -> Boolean = { false },
    /** 播放页手动挑节点 */
    onPickMvNode: (String) -> Unit = {},
    onQualityFailed: () -> Unit = {},
    // 视频社交：弹幕 / 评论 / 播放设置
    onOpenComments: () -> Unit = {},
    onCloseComments: () -> Unit = {},
    onLoadMoreComments: () -> Unit = {},
    /** 评论读失败后重试 */
    onRetryComments: () -> Unit = {},
    onLoadReplies: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    onCollapseReplies: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    onToggleDanmaku: () -> Unit = {},
    onDanmakuOpacity: (Float) -> Unit = {},
    onDanmakuArea: (Float) -> Unit = {},
    onDanmakuSize: (Int) -> Unit = {},
    onDanmakuSpeed: (Int) -> Unit = {},
    onVideoTimer: (Int) -> Unit = {},
    onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    onToggleBgAudio: () -> Unit = {},
    onAutoRotate: (Boolean) -> Unit = {},
    onAutoNextMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 播放页「重试」：重新解析这条的直链（抖音会重新现签） */
    onRetryMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 打开搜索页前把上一轮的查询/结果/模式清掉 */
    onResetSearch: () -> Unit = {},
    onPlayFrom: (List<Song>, Song, String?, String?) -> Unit = { _, song, _, _ -> onPlay(song) },
    onPlayAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    onShuffleAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    /** 蜻蜓直播电台：没有专辑可进，直接开播 */
    onPlayLiveRadio: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
    onMarkQueueKind: (String) -> Unit = {},
    onCloseAlbum: () -> Unit = {},
    onOpenArtist: (String, String) -> Unit = { _, _ -> },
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
    /** 调试直达：启动就打开搜索页（配合 `--es yanting_search` 取证） */
    initialSearchOpen: Boolean = false,
    /** 调试直达：启动就把某个 UP 主主页推上来（`--es yanting_space <mid>`） */
    initialSpace: Long? = null,
    /** 调试直达：启动就把某个抖音作者主页推上来（`--es yanting_dyspace <sec_uid>`） */
    initialDouyinSpace: String? = null,
    /** 评论写操作：点赞 / 设回复目标 / 取消回复 / 发出去 */
    onLikeComment: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    onReplyComment: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onSubmitComment: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit = { _, _ -> },
    /** 直播页：首屏 / 换一批 / 触底续页 / 搜直播间 / 清空搜索 */
    onLoadLive: (Boolean) -> Unit = {},
    onLoadMoreLive: () -> Unit = {},
    onSearchLive: (String) -> Unit = {},
    onClearLiveSearch: () -> Unit = {},
    onLoadLiveAreas: () -> Unit = {},
    onSelectLiveParent: (String) -> Unit = {},
    onSelectLiveArea: (String) -> Unit = {},
    onSelectLiveSort: (String) -> Unit = {},
    onSelectLiveFollow: () -> Unit = {},
    onToggleLiveFollow: (com.yanchi.music.data.model.LiveRoom) -> Unit = {},
    /** 当前直播主力源 id（`PrimarySource.of(SourceSlot.LIVE)`），直播页就地切换用 */
    livePrimaryId: String = "",
    onSwitchLivePrimary: (String) -> Unit = {},
    onEnsureLivePrimary: (String) -> Unit = {},
    /** 调试直达：启动直接播某条 B 站视频（`--es yanting_mv BV1xx…`），给弹幕/图片弹幕取证用 */
    initialMvBvid: String? = null,
    /** 配合 `yanting_mv` 的起播位置（`--es yanting_mv_start 270000`），默认 24s */
    initialMvStartMs: Long = 24_000L,
    onOpenMvByBvid: (String, Long) -> Unit = { _, _ -> },
    /** 当前 Activity 是否在系统画中画小窗（MainActivity 的 onPictureInPictureModeChanged 写入） */
    inPip: Boolean = false,
) {
    val context = LocalContext.current
    // 启动落在「音乐」页（用户要求）：进来就能看播放台和热歌榜，发现页退回第二入口
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    // 搜索页是「替换内容区」而不是覆盖层：它没有底部导航，但要保留迷你播放条
    var searchOpen by rememberSaveable { mutableStateOf(initialSearchOpen) }
    var overlays by remember { mutableStateOf<List<Overlay>>(emptyList()) }

    /**
     * 视频流「该不该出声」由整个页面的可见性裁决，而不是靠 `VideoScreen` 的 dispose 单点：
     * 切 tab 时它确实会 dispose，但旧逻辑用 `isPlaying()` 判断，播放器卡在缓冲时是 false，
     * 于是漏停、页面走了声音还留着（念澄 2026-12-15 真机日志：切到「我的」前 1 秒 isPlaying=true，
     * 切走后没有任何暂停记录）。实例归属（owner）由 VideoEngine 管，这里只管可见性。
     */
    val feedVisible = tab == AppTab.Video && !searchOpen &&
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
    // 调试直达 UP 主页：同一个 mid 只推一次（和登录直达同一套写法）
    var openedDirectSpace by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(initialSpace) {
        val mid = initialSpace
        if (mid != null && mid > 0L && mid != openedDirectSpace) {
            openedDirectSpace = mid
            overlays = overlays + Overlay.AuthorSpace(mid, "")
        }
    }
    LaunchedEffect(initialDouyinSpace) {
        val sec = initialDouyinSpace?.trim().orEmpty()
        if (sec.isNotEmpty()) overlays = overlays + Overlay.AuthorSpace(0L, "", sec)
    }
    // 调试直达某条视频：同一个 bvid 只触发一次
    var openedDirectMv by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(initialMvBvid, initialMvStartMs) {
        val bv = initialMvBvid?.trim().orEmpty()
        if (bv.isNotEmpty() && bv != openedDirectMv) {
            openedDirectMv = bv
            onOpenMvByBvid(bv, initialMvStartMs)
        }
    }
    var sourcesVersion by remember { mutableIntStateOf(0) }
    var playlistVersion by remember { mutableIntStateOf(0) }
    var queueOpen by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(PlayHistory.list(context)) }
    var mvHistory by remember { mutableStateOf(com.yanchi.music.data.local.MvHistory.list(context)) }
    // 点历史里的视频、而且有进度时先问一句：从上次接着看还是从头
    var resumeCandidate by remember { mutableStateOf<Pair<com.yanchi.music.data.model.MvItem, Long>?>(null) }

    fun push(overlay: Overlay) {
        overlays = overlays + overlay
    }

    fun pop() {
        val top = overlays.lastOrNull() ?: return
        overlays = overlays.dropLast(1)
        // 从登录页退出来，音源页要重读一次 cookie/开关状态
        if (top is Overlay.Login) sourcesVersion++
    }

    /**
     * 提示里带的页面跳转：由界面层翻译成真正的导航。
     * 提示的构造方（PlaybackController / 各 Controller）拿不到导航能力，
     * 所以只写「想跳去哪」（[com.yanchi.music.ui.NoticeRoute]），到这一层才落地。
     */
    fun openNoticeRoute(route: com.yanchi.music.ui.NoticeRoute) {
        when (route) {
            com.yanchi.music.ui.NoticeRoute.Player -> onExpand()
            is com.yanchi.music.ui.NoticeRoute.Tab -> {
                // 切栏就把搜索页和覆盖层收掉：用户点「查看」是要看那一栏，不是要看上一层的页面
                searchOpen = false
                overlays = emptyList()
                tab = route.tab
            }
            is com.yanchi.music.ui.NoticeRoute.Page -> {
                searchOpen = false
                push(route.overlay)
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
    LaunchedEffect(tab, state.current?.id) {
        if (tab == AppTab.Music && state.current == null) onEnsureHotQueue()
        // 第一次进直播页铺一屏推荐；已有内容就不动（切 tab 回来不打断正在看的那屏）
        if (tab == AppTab.Live && state.liveRooms.isEmpty() && !state.liveLoading) onLoadLive(false)
        // 分区树是进页才拉（一次就够，源没变树不会变）
        if (tab == AppTab.Live && state.liveAreas.isEmpty()) onLoadLiveAreas()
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
                        onLoadMoreMv = onLoadMoreSearchMv,
                        onSelectMode = onSelectMode,
                        onOpenArtist = onOpenArtist,
                        onOpenAlbum = onOpenAlbum,

                        onOpenMv = { mv ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMv(mv)
                        },
                    )

                    tab == AppTab.Video -> VideoScreen(
                        onOpenAuthor = { mv ->
                            // B 站用 mid，抖音按 sec_uid 开（它的主页接口只认 sec_uid，mid 恒为 0）
                            if (mv.authorMid > 0L) {
                                overlays = overlays + Overlay.AuthorSpace(
                                    mv.authorMid,
                                    mv.author,
                                    mv.authorSecUid,
                                )
                            } else if (mv.authorSecUid.isNotBlank()) {
                                overlays = overlays + Overlay.AuthorSpace(0L, mv.author, mv.authorSecUid)
                            }
                        },
                        video = state.discoverVideo,
                        loading = state.discoverLoading,
                        error = state.discoverError,
                        onOpen = { mv ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMv(mv)
                        },
                        onOpenAt = { mv, ms ->
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            onOpenMvAt(mv, ms)
                        },
                        startPosOf = onVideoStartPos,
                        onSavePos = onSaveVideoPos,
                        startPage = videoStartPage,
                        onSavePage = onSaveVideoPage,
                        onLoad = onLoadVideo,
                        onLoadMore = onLoadMoreVideo,
                        streams = state.videoStreams,
                        onNeedStream = onNeedVideoStream,
                        onNeedSocial = onNeedVideoSocial,
                        social = com.yanchi.music.ui.screens.mv.MvSocialUi(
                            danmaku = state.mvDanmaku,
                            danmakuFor = state.mvDanmakuFor,
                            commentsFor = state.mvCommentsFor,
                            comments = state.mvComments,
                            commentsLoading = state.mvCommentsLoading,
                            commentsError = state.commentsError,
                            commentCount = state.mvCommentCount,
                            commentsOpen = state.commentsOpen,
                            commentsMore = state.mvCommentsMore,
                            commentsHasMore = !state.mvCommentsEnd,
                            replies = state.mvReplies,
                            repliesLoading = state.mvRepliesLoading,
                            emoteRev = state.emoteRev,
                            danmakuOn = state.danmakuOn,
                            danmakuOpacity = state.danmakuOpacity,
                            danmakuArea = state.danmakuArea,
                            danmakuSize = state.danmakuSize,
                            danmakuSpeed = state.danmakuSpeed,
                            timerMin = state.mvTimerMin,
                            autoNext = state.mvAutoNext,
                            repeat = state.mvRepeat,
                            pauseAtEnd = state.mvPauseAtEnd,
                            bgAudio = state.mvBgAudio,
                            smallWindow = state.mvSmallWindow,
                            autoRotate = state.mvAutoRotate,
                            platform = state.mvPlatform,
                            canWriteComments = state.commentsCanWrite,
                            canPostImages = state.commentsCanPostImages,
                            commentsNeedPage = state.commentsNeedPage,
                            commentSending = state.mvCommentsSending,
                            commentLiked = state.mvCommentLiked,
                            replyRoot = state.mvReplyRoot,
                            replyToName = state.mvReplyToName,
                        ),
                        socialActions = com.yanchi.music.ui.screens.mv.MvSocialActions(
                            onOpenComments = { onOpenComments() },
                            onCloseComments = { onCloseComments() },
                            onLoadMoreComments = { onLoadMoreComments() },
                            onRetryComments = { onRetryComments() },
                            onLoadReplies = { onLoadReplies(it) },
                            onCollapseReplies = { onCollapseReplies(it) },
                            onLikeComment = { onLikeComment(it) },
                            onReplyComment = { onReplyComment(it) },
                            onCancelReply = { onCancelReply() },
                            onSubmitComment = { t, imgs -> onSubmitComment(t, imgs) },
                            onOpenUser = { c ->
                                if (c.userSecUid.isNotBlank()) {
                                    overlays = overlays + Overlay.AuthorSpace(0L, c.user, c.userSecUid)
                                } else if (c.userMid > 0L) {
                                    overlays = overlays + Overlay.AuthorSpace(c.userMid, c.user)
                                }
                            },
                            onToggleDanmaku = { onToggleDanmaku() },
                            onDanmakuOpacity = { onDanmakuOpacity(it) },
                            onDanmakuArea = { onDanmakuArea(it) },
                            onDanmakuSize = { onDanmakuSize(it) },
                            onDanmakuSpeed = { onDanmakuSpeed(it) },
                            onTimer = { onVideoTimer(it) },
                            onEndAction = { n, r, p -> onEndAction(n, r, p) },
                            onBgAudio = { onToggleBgAudio() },
                            onAutoRotate = { onAutoRotate(it) },
                        ),
                        streamsError = state.videoStreamErrors,
                        onRetryStream = onRetryVideoStream,
                        onStreamBroken = onVideoStreamBroken,
                        onFailoverStream = onFailoverVideoStream,
                        // 被全屏播放页或其它覆盖层盖住、或者已经切到别的 tab，这一页都不算「当前页面」。
                        // 少了最后一个条件就是「切到我的/音乐 tab 视频还在后台继续播」的病根。
                        active = state.playingMv == null && overlays.isEmpty() && tab == AppTab.Video,
                        playerOpen = state.playingMv != null,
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
                            // 电台卡片是「直播频率」还是「节目专辑」，由产出它的源自己申报
                            // （以前这里写 `hit.sourceId == "qingting"`，换个站就 404）；
                            // 荔枝主播用的是 host，点进去要的是主播详情页
                            if (com.yanchi.music.data.discover.ShelfHub.isLiveRadio(hit)) {
                                onPlayLiveRadio(hit.sourceId, hit.id, hit.name, hit.coverUrl)
                            } else {
                                onMarkQueueKind(hit.kind)
                                onOpenAlbum(hit.id, hit.sourceId)
                            }
                        },
                    )

                    tab == AppTab.Live -> LiveScreen(
                        rooms = state.liveRooms,
                        loading = state.liveLoading,
                        refreshing = state.liveRefreshing,
                        query = state.liveQuery,
                        error = state.liveError,
                        hasMore = state.liveHasMore,
                        onRefresh = { onLoadLive(true) },
                        onLoadMore = { onLoadMoreLive() },
                        onSearch = { q: String -> onSearchLive(q) },
                        onClearSearch = { onClearLiveSearch() },
                        onOpen = { room: com.yanchi.music.data.model.LiveRoom -> overlays = overlays + Overlay.LiveRoom(room) },
                        areas = state.liveAreas,
                        parent = state.liveParent,
                        area = state.liveArea,
                        sort = state.liveSort,
                        answered = state.liveAnswered,
                        onSelectParent = { id: String -> onSelectLiveParent(id) },
                        onSelectArea = { id: String -> onSelectLiveArea(id) },
                        onSelectSort = { s: String -> onSelectLiveSort(s) },
                        followed = state.liveFollowed,
                        followSelected = state.liveFollowSelected,
                        onSelectFollow = onSelectLiveFollow,
                        primaryId = livePrimaryId,
                        onSwitchPrimary = onSwitchLivePrimary,
                        onEnsurePrimary = onEnsureLivePrimary,
                    )

                    tab == AppTab.Music -> MusicScreen(
                        current = state.current,
                        queue = state.queue,
                        queueIndex = state.queueIndex,
                        quality = state.currentQuality,
                        selectedQuality = state.quality,
                        onSelectQuality = onSelectQuality,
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
                        hotState = state.hotState,
                        lyrics = state.lyrics,
                        onLoadHot = onLoadHot,
                        onPlayMode = onPlayMode,
                        onOpenSources = { push(Overlay.Sources) },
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
                        onOpenPlaylist = { id ->
                            com.yanchi.music.core.log.YLog.i("ui", "打开本机歌单 $id")
                            push(Overlay.Playlist("pl:$id"))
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
                !(tab == AppTab.Video && !searchOpen) &&
                !(tab == AppTab.Live && !searchOpen)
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
                        // 模拟器上长期分不清「点了没反应」和「事件被系统丢了」：留一行日志，点了就有痕
                        com.yanchi.music.core.log.YLog.i("ui", "点 tab -> ${selected.label}")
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

            is Overlay.LiveRoom -> OverlaySurface(zIndex = 2.6f) {
                val followKey = "${topOverlay.room.sourceId}:${topOverlay.room.id}"
                LiveRoomScreen(
                    room = topOverlay.room,
                    onClose = { pop() },
                    followed = followKey in state.liveFollowKeys,
                    onToggleFollow = { onToggleLiveFollow(topOverlay.room) },
                    inPip = inPip,
                )
            }

            is Overlay.AuthorSpace -> OverlaySurface(zIndex = 2f) {
                AuthorSpaceScreen(
                    mid = topOverlay.mid,
                    name = topOverlay.name,
                    douyinSecUid = topOverlay.secUid.ifBlank { null },
                    onBack = { pop() },
                    onOpenMv = { mv -> onOpenMv(mv) },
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
                    onOpenDouyinVerify = { push(Overlay.DouyinVerify) },
                    onClearHistory = {
                        PlayHistory.clear(context)
                        history = emptyList()
                    },
                    videoBgAudio = state.mvBgAudio,
                    videoAutoNext = state.mvAutoNext,
                    videoPauseAtEnd = state.mvPauseAtEnd,
                    videoAutoRotate = state.mvAutoRotate,
                    videoTimerMin = state.mvTimerMin,
                    onVideoBgAudio = { onToggleBgAudio() },
                    onVideoEndAction = { n, r, p -> onEndAction(n, r, p) },
                    onVideoAutoRotate = { onAutoRotate(it) },
                    onVideoTimer = { onVideoTimer(it) },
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
                        onOpenMv = { mv, ms ->
                            overlays = emptyList()
                            com.yanchi.music.data.local.MvHistory.add(context, mv)
                            mvHistory = com.yanchi.music.data.local.MvHistory.list(context)
                            // 看过一段才值得问；没进度的直接从 0 放，别拿弹窗烦人
                            if (ms > 5_000) resumeCandidate = mv to ms else onOpenMvAt(mv, 0L)
                        },
                        startPosOf = { mv -> onVideoStartPos(mv.id) },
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
                val plId = kind.removePrefix("pl:").takeIf { kind.startsWith("pl:") }
                val userList = remember(kind, playlistVersion) {
                    plId?.let { com.yanchi.music.data.local.PlaylistStore.get(context, it) }.let { pl ->
                        pl
                    }
                }
                val list = remember(kind, playlistVersion) {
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

            is Overlay.DouyinVerify -> OverlaySurface(zIndex = 2.2f) {
                DouyinVerifyScreen(onClose = { pop() })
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

        // 全局提示：浮在状态栏下面的小卡片，任何页面都在最上层（含 MV 全屏、直播间、登录页）。
        // 以前它挂在内容 Column 里、压在迷你播放条上方，视频流/直播间没有迷你条就错位。
        com.yanchi.music.ui.components.NoticeBar(
            notice = state.notice,
            modifier = Modifier.align(Alignment.TopCenter).zIndex(6f),
            onRoute = { route -> openNoticeRoute(route) },
        )

        // MV 视频页：不进覆盖层栈，它属于播放动作而不是页面导航 —— 关掉就回原来的列表
        state.playingMv?.let { mv ->
            BackHandler { onCloseMv() }
            Box(Modifier.fillMaxSize().zIndex(4f)) {
                MvPlayerScreen(
                    inPip = inPip,
                    mv = mv,
                    url = if (state.mvUrl.isNullOrBlank()) null else state.mvUrl,
                    audioUrl = state.mvAudioUrl,
                    headers = state.mvHeaders,
                    quality = state.mvQuality,
                    variants = state.mvVariants,
                    loading = state.mvLoading,
                    onClose = onCloseMv,
                    onPickQuality = onPickQuality,
                    onQualityFailed = onQualityFailed,
                    backgroundPlay = state.mvBgAudio,
                    onRetryPlay = { onRetryMv(mv) },
                    onFailoverPlayback = onFailoverMvPlayback,
                    nodes = state.mvNodes,
                    onPickNode = onPickMvNode,
                    startMs = state.mvStartMs,
                    pages = state.mvPages,
                    pageIndex = state.mvPage,
                    onPickPage = { p -> onOpenMvPage(mv, p.cid, p.page) },
                    // 退出播放页把看到哪儿交回视频流/历史，下次点它才有位置可接
                    onProgress = { ms -> onSaveVideoPos(mv.id, ms) },
                    onNeedSocial = { onNeedVideoSocial(mv) },
                    social = com.yanchi.music.ui.screens.mv.MvSocialUi(
                        danmaku = state.mvDanmaku,
                        danmakuFor = state.mvDanmakuFor,
                        commentsFor = state.mvCommentsFor,
                        comments = state.mvComments,
                        commentsLoading = state.mvCommentsLoading,
                        commentsError = state.commentsError,
                        commentCount = state.mvCommentCount,
                        commentsOpen = state.commentsOpen,
                        commentsMore = state.mvCommentsMore,
                        commentsHasMore = !state.mvCommentsEnd,
                        replies = state.mvReplies,
                        repliesLoading = state.mvRepliesLoading,
                        emoteRev = state.emoteRev,
                        danmakuOn = state.danmakuOn,
                        danmakuOpacity = state.danmakuOpacity,
                        danmakuArea = state.danmakuArea,
                        danmakuSize = state.danmakuSize,
                        danmakuSpeed = state.danmakuSpeed,
                        timerMin = state.mvTimerMin,
                        autoNext = state.mvAutoNext,
                        repeat = state.mvRepeat,
                        pauseAtEnd = state.mvPauseAtEnd,
                        bgAudio = state.mvBgAudio,
                        smallWindow = state.mvSmallWindow,
                        autoRotate = state.mvAutoRotate,
                        platform = state.mvPlatform,
                        canWriteComments = state.commentsCanWrite,
                        canPostImages = state.commentsCanPostImages,
                        commentsNeedPage = state.commentsNeedPage,
                        commentSending = state.mvCommentsSending,
                        commentLiked = state.mvCommentLiked,
                        replyRoot = state.mvReplyRoot,
                        replyToName = state.mvReplyToName,
                    ),
                    socialActions = com.yanchi.music.ui.screens.mv.MvSocialActions(
                        onOpenComments = { onOpenComments() },
                        onCloseComments = { onCloseComments() },
                        onLoadMoreComments = { onLoadMoreComments() },
                        onRetryComments = { onRetryComments() },
                        onLoadReplies = { onLoadReplies(it) },
                        onCollapseReplies = { onCollapseReplies(it) },
                        onLikeComment = { onLikeComment(it) },
                        onReplyComment = { onReplyComment(it) },
                        onCancelReply = { onCancelReply() },
                        onSubmitComment = { t, imgs -> onSubmitComment(t, imgs) },
                        onOpenUser = { c ->
                            if (c.userSecUid.isNotBlank()) {
                                overlays = overlays + Overlay.AuthorSpace(0L, c.user, c.userSecUid)
                            } else if (c.userMid > 0L) {
                                overlays = overlays + Overlay.AuthorSpace(c.userMid, c.user)
                            }
                        },
                        onToggleDanmaku = { onToggleDanmaku() },
                        onDanmakuOpacity = { onDanmakuOpacity(it) },
                        onDanmakuArea = { onDanmakuArea(it) },
                        onDanmakuSize = { onDanmakuSize(it) },
                        onDanmakuSpeed = { onDanmakuSpeed(it) },
                        onTimer = { onVideoTimer(it) },
                        onEndAction = { n, r, p -> onEndAction(n, r, p) },
                        onBgAudio = { onToggleBgAudio() },
                        onAutoRotate = { onAutoRotate(it) },
                        onAutoNext = { onAutoNextMv(mv) },
                        onTimerUp = { onVideoTimer(0) },
                    ),
                )
            }
        }

        // 「接着看？」：历史里点视频才弹，选哪个都明确写出来，避免又变成「一打开就跳 100 秒」
        resumeCandidate?.let { (mv, ms) ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { resumeCandidate = null },
                title = { Text("接着上次看？") },
                text = {
                    Text(
                        "《${mv.title}》上次看到 ${com.yanchi.music.ui.format.formatPlayTime(ms)}，继续还是从头？",
                        fontSize = 14.sp,
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            resumeCandidate = null
                            com.yanchi.music.core.log.YLog.i("video", "历史续播：从 ${ms}ms 接着看 ${mv.id}")
                            onOpenMvAt(mv, ms)
                        },
                    ) { Text("从上次继续") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            resumeCandidate = null
                            com.yanchi.music.core.log.YLog.i("video", "历史续播：从头看 ${mv.id}")
                            onOpenMvAt(mv, 0L)
                        },
                    ) { Text("从头播放") }
                },
            )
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
                    hint = state.notice?.text,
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


