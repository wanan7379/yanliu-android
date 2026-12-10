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
import com.yanchi.music.ui.AppScaffold
import com.yanchi.music.ui.MusicViewModel
import com.yanchi.music.ui.theme.YanTingTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也不影响播放，仅没有通知卡片 */ }

    private var vmRef: MusicViewModel? = null
    private var pendingAudioUri: android.net.Uri? = null
    /** 调试直达：onCreate / onNewIntent 都能写，驱动 AppScaffold 直接推登录页 */
    private val loginDirect = mutableStateOf<String?>(null)

    private var shotTarget: String? = null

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

        // Android 13+ 通知需要运行时授权，否则系统播放卡片不显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            // 外观：只有两档，默认深色；切换立刻重组成新配色并写本地
            var darkTheme by remember { mutableStateOf(ThemePrefs.isDark()) }
            YanTingTheme(darkTheme = darkTheme) {
                val vm: MusicViewModel = viewModel()
                vmRef = vm
                val state by vm.state.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) {
                    pendingAudioUri?.let {
                        vm.playLocalUri(it)
                        pendingAudioUri = null
                    }
                    shotTarget?.let { path ->
                        delay(1600)
                        saveShot(path)
                        shotTarget = null
                    }
                }
                AppScaffold(
                    state = state,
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
                    onBookMode = vm::setBookMode,
                    onRadioMode = vm::setRadioMode,
                    onMvMode = vm::setMvMode,
                    onVideoMode = vm::setVideoMode,
                    onLoadVideo = { vm.loadVideo(false) },
                    onLoadMoreVideo = { vm.loadMoreVideo() },
                    onOpenMv = vm::openMv,
                    onCloseMv = vm::closeMv,
                    onPickQuality = vm::switchMvQuality,
                    onNeedVideoStream = vm::requestVideoStream,
                    onRetryVideoStream = vm::retryVideoStream,
                    onVideoStreamBroken = vm::markVideoStreamDead,
                    onQualityFailed = vm::revertMvQuality,
                    onToggleBackgroundPlay = vm::toggleMvBackgroundPlay,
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
                    darkTheme = darkTheme,
                    onToggleTheme = { dark ->
                        ThemePrefs.setDark(dark)
                        darkTheme = dark
                    },
                    onEnsureHotQueue = vm::ensureHotQueue,
                    initialLogin = loginDirect.value,
                    onLoadHot = vm::retryHotQueue,
                    onRotate = {
                        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        requestedOrientation = if (land) {
                            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.takeAudioUri()?.let { vmRef?.playLocalUri(it) ?: run { pendingAudioUri = it } }
        intent.getStringExtra(EXTRA_LOGIN)?.let { loginDirect.value = it }
        intent.getStringExtra(EXTRA_SHOT)?.let { path ->
            // 这台上模拟器的 GPU 合成抓不到帧，只能让 App 自己用 CPU 把界面画进 Bitmap
            window.decorView.postDelayed({ saveShot(path) }, 1200)
        }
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

    companion object {
        const val EXTRA_SHOT = "yanting_shot_path"
        /** 调试直达登录页：值填 sourceId，如 migu / netease */
        const val EXTRA_LOGIN = "yanting_login"
    }

    private fun Intent.takeAudioUri(): android.net.Uri? =
        takeIf { it.action == Intent.ACTION_VIEW || it.action == Intent.ACTION_SEND }?.data
}

