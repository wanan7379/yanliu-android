package com.yanchi.music

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import kotlinx.coroutines.delay
import com.yanchi.music.core.log.YLog
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.yanchi.music.data.local.ThemePrefs
import com.yanchi.music.data.local.LocalLibrary
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yanchi.music.ui.AppActions
import com.yanchi.music.ui.AppLaunch
import com.yanchi.music.ui.AppScaffold
import com.yanchi.music.ui.MusicViewModel
import com.yanchi.music.ui.theme.YanTingTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也不影响播放，仅没有通知卡片 */ }

    private var vmRef: MusicViewModel? = null
    /** 是不是这一次冷启动带着「跑解析回归」的意图：ViewModel 就绪后再触发 */
    private var pendingRegress = false
    /** 调试直达搜索：`--es yanting_search "无畏契约赛事"`，启动/onNewIntent 都认 */
    private var pendingSearch: String? = null
    private var pendingAudioUri: android.net.Uri? = null
    /** 调试直达：onCreate / onNewIntent 都能写，驱动 AppScaffold 直接推登录页 */
    private val loginDirect = mutableStateOf<String?>(null)
    /** 调试直达：启动直接把某个 UP 主主页推上来（--es yanting_space <mid>） */
    private val spaceDirect = mutableStateOf<Long?>(null)
    /** 调试直达：抖音作者主页（`--es yanting_dyspace <sec_uid>`） */
    private val dySpaceDirect = mutableStateOf<String?>(null)
    /** 调试直达：启动直接播某条 B 站视频（--es yanting_mv BV1xx…），弹幕取证用 */
    private val mvDirect = mutableStateOf<String?>(null)
    /** 配合 mvDirect 的起播位置（毫秒）：图片来源弹幕只集中在某几秒，得能直接坐到那里 */
    private val mvStartMs = mutableStateOf(24_000L)
    /** 当前 Activity 是否在系统画中画小窗（直播间进入 PiP 时由系统回调写入） */
    private val pipMode = mutableStateOf(false)

    private var shotTarget: String? = null
    private var debugTab: com.yanchi.music.ui.components.AppTab? = null
    private var debugComments = false

    /** 读本机音频权限，结果回来就重新扫一次；被拒也只是本地页显示授权引导 */
    private val localAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { vmRef?.refreshLocal() }


    override fun onCreate(savedInstanceState: Bundle?) {
        // 系统栏跟着页面：深浅色都由系统栏自己判断图标颜色，不再写死白字，
        // 否则切到浅色主题时状态栏图标会消失
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = androidx.activity.SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        super.onCreate(savedInstanceState)
        pendingAudioUri = intent?.takeAudioUri()
        shotTarget = intent?.getStringExtra(EXTRA_SHOT)
        intent?.getStringExtra(EXTRA_LOGIN)?.let { loginDirect.value = it }
        intent?.getStringExtra(EXTRA_TAB)?.let { v ->
            debugTab = when (v.lowercase()) {
                "video" -> com.yanchi.music.ui.components.AppTab.Video
                "discover" -> com.yanchi.music.ui.components.AppTab.Discover
                "mine" -> com.yanchi.music.ui.components.AppTab.Mine
                else -> com.yanchi.music.ui.components.AppTab.Music
            }
        }
        debugComments = intent?.getStringExtra(EXTRA_PANEL) == "comments"
        pendingRegress = intent?.getBooleanExtra(EXTRA_REGRESS, false) == true
        pendingSearch = intent?.getStringExtra(EXTRA_SEARCH)?.takeIf { it.isNotBlank() }
        intent?.getStringExtra(EXTRA_SPACE)?.toLongOrNull()?.let { spaceDirect.value = it }
        intent?.getStringExtra(EXTRA_DYSPACE)?.trim()?.takeIf { it.isNotEmpty() }?.let { dySpaceDirect.value = it }
        intent?.getStringExtra(EXTRA_MV)?.trim()?.takeIf { it.startsWith("BV") }?.let { mvDirect.value = it }
        intent?.getStringExtra(EXTRA_MV_START)?.toLongOrNull()?.takeIf { it >= 0 }?.let { mvStartMs.value = it }
        // 总线面板（B0）只能在视频域里看，所以顺手把 tab 切到 video
        if (intent?.getStringExtra(EXTRA_PANEL) == "bus") {
            com.yanchi.music.ui.screens.mv.BusPanelAutoOpen.request()
            debugTab = com.yanchi.music.ui.components.AppTab.Video
        }

        // Android 13+ 通知需要运行时授权，否则系统播放卡片不显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // 带搜索词启动时直接把搜索页打开，便于抓图取证
        val startSearchOpen = pendingSearch != null
        setContent {
            // 外观：只有两档，默认深色；切换立刻重组成新配色并写本地
            var darkTheme by remember { mutableStateOf(ThemePrefs.isDark()) }
            YanTingTheme(darkTheme = darkTheme) {
                val vm: MusicViewModel = viewModel()
                vmRef = vm
                val state by vm.state.collectAsStateWithLifecycle()
                // 前台才轮询「关注的主播谁开播了」；后台停掉（不做系统通知/前台服务）
                val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
                androidx.compose.runtime.DisposableEffect(life) {
                    val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                        when (e) {
                            androidx.lifecycle.Lifecycle.Event.ON_START -> vm.setLiveForeground(true)
                            androidx.lifecycle.Lifecycle.Event.ON_STOP -> vm.setLiveForeground(false)
                            else -> Unit
                        }
                    }
                    life.lifecycle.addObserver(obs)
                    if (life.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        vm.setLiveForeground(true)
                    }
                    onDispose {
                        life.lifecycle.removeObserver(obs)
                        vm.setLiveForeground(false)
                    }
                }
                LaunchedEffect(Unit) {
                    // B10 回归要在 ViewModel 就绪之后跑，冷启动时由这里触发一次
                    if (pendingRegress) {
                        pendingRegress = false
                        delay(600)
                        runSourceRegress(intent)
                    }
                    pendingSearch?.let { q ->
                        pendingSearch = null
                        delay(300)
                        YLog.i("debug", "按启动参数搜索: $q")
                        vm.setQuery(q)
                        vm.search()
                    }
                    pendingAudioUri?.let {
                        vm.playLocalUri(it)
                        pendingAudioUri = null
                    }
                    shotTarget?.let { path ->
                        delay(1600)
                        saveShot(path)
                        shotTarget = null
                    }
                    if (debugComments) {
                        delay(1500)
                        vm.openComments()
                        YLog.i("debug", "按启动参数打开评论面板")
                    }
                }
                AppScaffold(
                    state = state,
                    actions = AppActions(
                        onQueryChange = vm::setQuery,
                        onSearch = vm::search,
                        onResetSearch = vm::resetSearch,
                        onPlay = vm::play,
                        onPlayInQueue = vm::playInQueue,
                        onCycleRepeatMode = vm::cycleRepeatMode,
                        onSelectQuality = vm::setQuality,
                        onToggle = vm::togglePlay,
                        onSeek = vm::seekTo,
                        onExpand = { vm.expandPlayer(true) },
                        onCollapse = { vm.expandPlayer(false) },
                        onNext = vm::next,
                        onPrev = vm::prev,
                        onPlayNext = vm::enqueueNext,
                        onLoadMore = vm::loadMore,
                        onSelectMode = vm::setSearchMode,
                        onLikeComment = { c -> vm.likeComment(c) },
                        onReplyComment = { c -> vm.setReplyTarget(c) },
                        onCancelReply = { vm.clearReplyTarget() },
                        onSubmitComment = { text, imgs -> vm.submitComment(text, imgs) },
                        onLoadLive = { refresh -> vm.loadLive(refresh) },
                        onLoadMoreLive = { vm.loadMoreLive() },
                        onSearchLive = { q -> vm.searchLive(q) },
                        onClearLiveSearch = { vm.clearLiveSearch() },
                        onLoadLiveAreas = { vm.loadLiveAreas() },
                        onSelectLiveParent = { id -> vm.selectLiveParent(id) },
                        onSelectLiveArea = { id -> vm.selectLiveArea(id) },
                        onSelectLiveSort = { sort -> vm.selectLiveSort(sort) },
                        onSelectLiveFollow = { vm.selectLiveFollow() },
                        onSwitchLivePrimary = { id -> vm.switchLivePrimary(id) },
                        onEnsureLivePrimary = { id -> vm.ensureLivePrimary(id) },
                        onToggleLiveFollow = { room -> vm.toggleLiveFollow(room) },
                        onLoadVideo = { vm.loadVideo(false) },
                        onLoadMoreVideo = { vm.loadMoreVideo() },
                        onLoadMoreSearchMv = { vm.loadMoreSearchMv() },
                        onOpenMv = { vm.openMv(it) },
                        onOpenMvAt = { mv, ms -> vm.openMv(mv, startMs = ms) },
                        onOpenMvPage = { mv, cid, page -> vm.openMv(mv, cid = cid, page = page) },
                        onPlayMode = vm::playMode,
                        onVideoStartPos = vm::videoPosOf,
                        onSaveVideoPos = vm::saveVideoPos,
                        onSaveVideoPage = vm::saveVideoPageIndex,
                        onCloseMv = vm::closeMv,
                        onPickQuality = vm::switchMvQuality,
                        onNeedVideoStream = vm::requestVideoStream,
                        onNeedVideoSocial = { mv -> vm.loadVideoSocial(mv, 0L) },
                        onRetryVideoStream = vm::retryVideoStream,
                        onVideoStreamBroken = vm::markVideoStreamDead,
                        onFailoverVideoStream = vm::failoverVideoStream,
                        onFailoverMvPlayback = vm::failoverMvPlayback,
                        onPickMvNode = vm::pickMvNode,
                        onQualityFailed = vm::revertMvQuality,
                        onOpenComments = vm::openComments,
                        onCloseComments = vm::closeComments,
                        onLoadMoreComments = vm::loadMoreComments,
                        onRetryComments = vm::retryComments,
                        onLoadReplies = vm::loadReplies,
                        onCollapseReplies = vm::collapseReplies,
                        onToggleDanmaku = vm::toggleDanmaku,
                        onDanmakuOpacity = vm::setDanmakuOpacity,
                        onDanmakuArea = vm::setDanmakuArea,
                        onDanmakuSize = vm::setDanmakuSize,
                        onDanmakuSpeed = vm::setDanmakuSpeed,
                        onVideoTimer = vm::setVideoTimer,
                        onEndAction = { n, r, p -> vm.setEndAction(n, r, p) },
                        onToggleBgAudio = vm::toggleBgAudio,
                        onAutoRotate = vm::setAutoRotate,
                        onAutoNextMv = vm::nextMv,
                        onRetryMv = { vm.openMv(it, resign = true) },
                        onDiscoverTab = vm::setDiscoverTab,
                        onDiscoverRefresh = { vm.loadDiscover(refresh = true) },
                        onDiscoverMore = vm::loadMoreDiscover,
                        onDiscoverMvCat = vm::setMvCategory,
                        onDiscoverBookCat = vm::setBookCategory,
                        onDiscoverRadioRegion = vm::setRadioRegion,
                        onPlayFrom = { list, song, title, cover -> vm.playFrom(list, song, title, cover) },
                        onPlayAll = { list, title, cover -> vm.playAll(list, title, cover) },
                        onShuffleAll = { list, title, cover -> vm.shuffleAll(list, title, cover) },
                        onOpenAlbum = vm::openAlbum,
                        onPlayLiveRadio = vm::playLiveRadio,
                        onMarkQueueKind = vm::markQueueKind,
                        onCloseAlbum = vm::closeAlbum,
                        onOpenArtist = vm::openArtist,
                        onCloseArtist = vm::closeArtist,
                        onToggleFavorite = vm::toggleFavorite,
                        onRefreshLocal = vm::refreshLocal,
                        onPlayLocalAt = vm::playLocalAt,
                        onRequestLocalPermission = {
                            localAudioPermission.launch(LocalLibrary.permissionName())
                        },
                        onToggleTheme = { dark ->
                            ThemePrefs.setDark(dark)
                            darkTheme = dark
                        },
                        onEnsureHotQueue = vm::ensureHotQueue,
                        onOpenMvByBvid = vm::openMvByBvid,
                        onLoadHot = vm::retryHotQueue,
                        onRotate = {
                            val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                            requestedOrientation = if (land) {
                                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            }
                        },
                    ),
                    launch = AppLaunch(
                        searchOpen = startSearchOpen,
                        tab = debugTab ?: com.yanchi.music.ui.components.AppTab.Music,
                        login = loginDirect.value,
                        space = spaceDirect.value,
                        douyinSpace = dySpaceDirect.value,
                        mvBvid = mvDirect.value,
                        mvStartMs = mvStartMs.value,
                    ),
                    livePrimaryId = vm.livePrimaryId(),
                    videoStartPage = vm.videoPageIndex(),
                    darkTheme = darkTheme,
                    inPip = pipMode.value,
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 按 Home / 切到别的应用：谁有画面谁进小窗，开关在设置页（直播 / 视频各一条）
        when (com.yanchi.music.ui.pip.PipEntry.enterAuto(this)) {
            com.yanchi.music.ui.pip.PipEntry.Kind.Live -> YLog.i("pip", "按 Home -> 直播间进入画中画")
            com.yanchi.music.ui.pip.PipEntry.Kind.Video -> YLog.i("pip", "按 Home -> 视频进入画中画")
            null -> Unit
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipMode.value = isInPictureInPictureMode
        YLog.i("pip", "画中画状态 -> ${if (isInPictureInPictureMode) "小窗" else "全屏"}")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.takeAudioUri()?.let { vmRef?.playLocalUri(it) ?: run { pendingAudioUri = it } }
        intent.getStringExtra(EXTRA_LOGIN)?.let { loginDirect.value = it }
        intent.getStringExtra(EXTRA_SPACE)?.toLongOrNull()?.let { spaceDirect.value = it }
        intent.getStringExtra(EXTRA_DYSPACE)?.trim()?.takeIf { it.isNotEmpty() }?.let { dySpaceDirect.value = it }
        intent.getStringExtra(EXTRA_MV)?.trim()?.takeIf { it.startsWith("BV") }?.let { mvDirect.value = it }
        intent.getStringExtra(EXTRA_MV_START)?.toLongOrNull()?.takeIf { it >= 0 }?.let { mvStartMs.value = it }
        if (intent.getBooleanExtra(EXTRA_GATE_SELFTEST, false)) gateSelfTest()
        if (intent.getBooleanExtra(EXTRA_REGRESS, false)) runSourceRegress(intent)
        intent.getStringExtra(EXTRA_SEARCH)?.takeIf { it.isNotBlank() }?.let { q ->
            YLog.i("debug", "onNewIntent 搜索: $q")
            vmRef?.setQuery(q)
            vmRef?.search()
        }
        intent.getStringExtra(EXTRA_SHOT)?.let { path ->
            // 这台上模拟器的 GPU 合成抓不到帧，只能让 App 自己用 CPU 把界面画进 Bitmap
            window.decorView.postDelayed({ saveShot(path) }, 1200)
        }
    }

    /**
     * 限速器自检：在真机上验证「同域名排队」和「412 后冷却」这两条逻辑，
     * 不依赖任何外网，跑一次 1 秒左右。只在 `--ez yanting_gate_selftest true` 时触发。
     */
    private fun gateSelfTest() {
        Thread {
            val host = "selftest.yanchi.local"
            val hit = "https://$host/x/web-interface/view?bvid=SELFTEST"
            val other = "https://$host/x/player/playurl?bvid=SELFTEST"
            val identity = "https://$host/x/frontend/finger/spi"
            val t0 = System.currentTimeMillis()
            repeat(6) { com.yanchi.music.core.network.HostGate.await(hit) }
            val cost = System.currentTimeMillis() - t0
            // 6 次、间隔 120ms，首尾至少 5 个间隔 → 期望 ≥600ms
            YLog.i("rate", "自检 6 次排队耗时 ${cost}ms（期望 ≥600ms）")
            com.yanchi.music.core.network.HostGate.note(hit, 412)
            val blocked = runCatching { com.yanchi.music.core.network.HostGate.await(hit) }
            YLog.i(
                "rate",
                if (blocked.isFailure) "自检 同族第二条被拦下：${blocked.exceptionOrNull()?.message}"
                else "自检 失败：412 之后同族仍然放行"
            )
            // 0.18.12 新口径：冷却只锁被踩的那一族，别族和身份请求必须照常放行
            val otherOk = runCatching { com.yanchi.music.core.network.HostGate.await(other) }.isSuccess
            val idOk = runCatching { com.yanchi.music.core.network.HostGate.await(identity) }.isSuccess
            YLog.i(
                "rate",
                "自检 分族放行：别族=${if (otherOk) "放行" else "被锁(错)"} / 身份=${if (idOk) "放行" else "被锁(错)"}"
            )
            YLog.i("rate", "自检 冷却态 cooling=${com.yanchi.music.core.network.HostGate.cooling(hit)}")
        }.start()
    }

    /** 软件渲染抓图：把 decorView 直接画到 Bitmap，绕过 GPU 合成，供测试报告取证 */
    private fun saveShot(path: String) {
        try {
            val v = window.decorView
            YLog.i("shot", "开始抓图 ${v.width}x${v.height} layerType=${v.layerType}")
            if (v.width <= 0 || v.height <= 0) {
                YLog.w("shot", "decorView 尺寸为 0，放弃")
                return
            }
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            try {
                v.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                v.invalidate()
                v.draw(canvas)
            } finally {
                v.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            // 外部存储 app 专属目录只能经 Context 拿，自己 new File 去 mkdirs 在 Android 11+ 建不出来
            val dir = File(getExternalFilesDir(null) ?: filesDir, "shots").apply { mkdirs() }
            val f = File(dir, File(path).name)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            YLog.i("shot", "已写入 $path ${f.length()} 字节")
            bmp.recycle()
        } catch (t: Throwable) {
            YLog.e("shot", "截图失败", t)
        }
    }

    /** B10：`--ez yanting_regress true` 触发一次全源解析回归（可选 `--es yanting_regress_query "jay"`） */
    private fun runSourceRegress(intent: Intent) {
        val q = intent.getStringExtra(EXTRA_REGRESS_QUERY)?.takeIf { it.isNotBlank() } ?: "jay"
        val vm = vmRef
        if (vm == null) {
            YLog.w("regress", "ViewModel 还没就绪，跳过")
            return
        }
        vm.runSourceRegress(q)
    }

    companion object {
        const val EXTRA_SHOT = "yanting_shot_path"
        const val EXTRA_REGRESS = "yanting_regress"
        const val EXTRA_REGRESS_QUERY = "yanting_regress_query"
        const val EXTRA_GATE_SELFTEST = "yanting_gate_selftest"
        /** 调试直达登录页：值填 sourceId，如 migu / netease */
        const val EXTRA_LOGIN = "yanting_login"
        const val EXTRA_TAB = "yanting_tab"
        const val EXTRA_SPACE = "yanting_space"
        const val EXTRA_MV = "yanting_mv"
        const val EXTRA_MV_START = "yanting_mv_start"
        /** 调试直达：抖音作者主页（sec_uid） */
        const val EXTRA_DYSPACE = "yanting_dyspace"
        const val EXTRA_PANEL = "yanting_panel"
        /** 调试直达搜索：`--es yanting_search "关键词"`（会顺便打开搜索页） */
        const val EXTRA_SEARCH = "yanting_search"
    }

    private fun Intent.takeAudioUri(): android.net.Uri? =
        takeIf { it.action == Intent.ACTION_VIEW || it.action == Intent.ACTION_SEND }?.data
}

