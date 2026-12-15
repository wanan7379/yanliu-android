package com.yanchi.music.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.provider.Settings
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.VideoScale
import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.bus.VideoStreamPayload
import com.yanchi.music.player.PlaybackHeaders
import com.yanchi.music.player.PlaybackHub
import com.yanchi.music.player.VideoEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.view.View
import com.yanchi.music.ui.components.scrubDeltaMs
import com.yanchi.music.ui.components.snapMs
import com.yanchi.music.ui.screens.mv.DanmakuLayer
import com.yanchi.music.ui.screens.mv.CommentsPanel
import com.yanchi.music.ui.screens.mv.BusDebugPanel
import com.yanchi.music.ui.screens.mv.BusPanelAutoOpen
import com.yanchi.music.ui.screens.mv.VideoSettingsPanel
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.components.PlayerSeekBar
import com.yanchi.music.ui.theme.Palette

/**
 * MV 播放页。
 *
 * 这里**故意不复用后台播放器的 MediaSession**：那条链路只有音频输出口，
 * 视频画面传不进单独的 ExoPlayer 实例里；而且 MV 是一次性的，退出就该释放。
 * 所以这一页自己 new 一个 ExoPlayer + PlayerView，请求头沿用 PlaybackHeaders 的快照（B 站 CDN 认 Referer/UA）。
 *
 * 直链来源：B 站 playurl 的 fnval=16（dash）。高清档（720P/1080P）在这里是**音视频两路**，
 * 所以这一页用 MergingMediaSource 把 video + audio 合成一条；只有老视频退化成 durl 单文件时才单路。
 * 之前只用 fnval=1 的 durl，音视频虽合一但最高 360P —— 这是"登录了还是 360p"的真因，不是登录没生效。
 */
@OptIn(UnstableApi::class)
@Composable
fun MvPlayerScreen(
    mv: MvItem,
    url: String?,
    /** dash 的音轨；非空就要和视频合流 */
    audioUrl: String? = null,
    /**
     * 这条直链要带的请求头（B 站是 UA + Referer + Origin + Cookie）。
     * 以前这里写死 `null`，结果「从历史/搜索直接点 MV」拿不到 Referer，CDN 回 403；
     * 从视频流点全屏不炸，是因为那时源已经挂好了、没重挂。
     */
    headers: Map<String, String>? = null,
    quality: String = "",
    /** 这份 dash 里能选的其它档位；空就不显示画质按钮（抖音直链只有一档） */
    variants: List<com.yanchi.music.data.model.MvVariant> = emptyList(),
    loading: Boolean,
    onClose: () -> Unit,
    onPickQuality: (com.yanchi.music.data.model.MvVariant) -> Unit = {},
    /** 切档后这条播不动：交回 VM 退回上一档，别让画面停在黑屏 */
    onQualityFailed: () -> Unit = {},
    /** 后台播放开关：关着切后台就暂停，开着继续放 */
    backgroundPlay: Boolean = false,
    /** 这条播不动时重来一次（抖音直链过期很常见，重来会重新现签） */
    onRetryPlay: () -> Unit = {},
    /** 起不来时换下一个节点，true = 换了可以接着试 */
    onFailoverPlayback: () -> Boolean = { false },
    /** 这条可用的节点（第一条是当前）；多于一条时顶栏出现「节点」入口 */
    nodes: List<String> = emptyList(),
    onPickNode: (String) -> Unit = {},
    /** 进来时接上的位置（毫秒）：从视频流点全屏带过来，无缝接着看 */
    startMs: Long = 0L,
    /** B 站这条的分 P 列表；多于一个才在底部出现「P1/3」入口 */
    pages: List<com.yanchi.music.data.source.bilibili.BiliPage> = emptyList(),
    /** 当前是第几 P */
    pageIndex: Int = 1,
    /** 切 P：换的是同一条视频里的另一段，位置一律从 0 开始 */
    onPickPage: (com.yanchi.music.data.source.bilibili.BiliPage) -> Unit = {},
    /** 播放位置每秒回传一次，退出/切走时也补最后一次，视频流和历史靠它续播 */
    onProgress: (Long) -> Unit = {},
    social: MvSocialUi = MvSocialUi(),
    socialActions: MvSocialActions = MvSocialActions(),
    /**
     * 进页面时补拉这条的弹幕/评论。
     *
     * 以前只有视频流页会调它 —— 从历史、搜索、`yanting_mv` 直达进来的 MV 页，
     * 弹幕层一直是空的，日志里连一条 `弹幕 seg` 都不会有。这里补一个入口，空表才拉。
     */
    onNeedSocial: () -> Unit = {},
) {
    val context = LocalContext.current
    LaunchedEffect(mv.id) {
        if (social.danmaku.isEmpty() && social.comments.isEmpty()) onNeedSocial()
    }
    var player by remember(mv.id) { mutableStateOf<ExoPlayer?>(null) }
    var playWhenReady by remember(mv.id) { mutableStateOf(true) }
    var positionTick by remember(mv.id) { mutableIntStateOf(0) }
    var qualitySheet by remember(mv.id) { mutableStateOf(false) }
    var pageSheet by remember(mv.id) { mutableStateOf(false) }
    var nodeSheet by remember(mv.id) { mutableStateOf(false) }
    var speedSheet by remember(mv.id) { mutableStateOf(false) }
    // 默认倍速从偏好读：以前每条视频都要重新选一次 1.25x / 1.5x（B14）
    var playbackSpeed by remember(mv.id) {
        mutableFloatStateOf(com.yanchi.music.data.local.VideoPlayPrefs.speed())
    }
    // 底部进度条用的实时位置/总长
    var posMs by remember(mv.id) { mutableLongStateOf(0L) }
    var durMs by remember(mv.id) { mutableLongStateOf(0L) }
    // 播放失败（403 / 直链过期 / 解码不了）时给个明面上的提示，别让用户对着黑屏发愣
    var playbackError by remember(mv.id) { mutableStateOf<String?>(null) }
    // 视频宽高比（宽/高）：<1 是竖屏片子，>1 是横屏片子；null = 还没拿到首帧尺寸
    var videoAspect by remember(mv.id) { mutableStateOf<Float?>(null) }
    // 用户手动按了旋转键就按他的，别让自动判断立刻把方向抢回去
    var manualLandscape by remember(mv.id) { mutableStateOf<Boolean?>(null) }
    // 控件是否显示。默认常显；3 秒无操作或按「沉浸」才收起
    var controlsVisible by remember(mv.id) { mutableStateOf(true) }
    // 沉浸式：只有进这个状态才藏系统栏（状态栏 + 导航栏），
    // 平时播放页照样能看到时间电量，退出沉浸 / 离开页面一定还原
    var immersive by remember(mv.id) { mutableStateOf(false) }
    // 视窗填充：自动 / 铺满 / 适应 / 拉伸，点一下换下一档，选择记在本地
    var scaleMode by remember { mutableStateOf(com.yanchi.music.data.local.VideoViewPrefs.scale()) }
    // 自动档按片子自己的比例判：竖片子铺满、横片子适应（和以前写死的规则一致）
    val effectiveScale = if (scaleMode == com.yanchi.music.data.model.VideoScale.AUTO) {
        if ((videoAspect ?: 1f) < 1f) com.yanchi.music.data.model.VideoScale.FILL else com.yanchi.music.data.model.VideoScale.FIT
    } else scaleMode
    var lastAction by remember(mv.id) { mutableLongStateOf(System.currentTimeMillis()) }
    // 长按 2 倍速时的角标：松手就消失
    var speedHint by remember(mv.id) { mutableStateOf(false) }
    var settingsPanel by remember(mv.id) { mutableStateOf(false) }
    var busOpen by remember { mutableStateOf(BusPanelAutoOpen.take()) }
    // 横向拖动时的目标时间（null = 没在拖）；和视频流那条一样，松手才 seek
    var scrubMs by remember(mv.id) { mutableStateOf<Long?>(null) }
    // 「后台播放」不是摆设：关着时 App 退到后台（ON_STOP）就把视频暂停，
    // 开着才允许延续。以前这个开关只改颜色和文字，player 根本没被管到。
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, backgroundPlay) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && !backgroundPlay) {
                player?.let { p ->
                    if (p.isPlaying) {
                        p.pause()
                        playWhenReady = false
                        YLog.i("mv", "后台播放关 + 退到后台 -> 视频暂停")
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 3 秒没有新动作就自动进沉浸：播放中才会收，暂停时控件一直留着
    LaunchedEffect(lastAction, playWhenReady, immersive) {
        if (!playWhenReady || immersive) return@LaunchedEffect
        val idleLeft = 3000L - (System.currentTimeMillis() - lastAction)
        if (idleLeft > 0) kotlinx.coroutines.delay(idleLeft)
        // 睡醒再确认一次：这期间只要有人碰过任何控件，lastAction 就变了，这条 effect 已经重启
        if (System.currentTimeMillis() - lastAction >= 3000L && playWhenReady && !immersive) {
            immersive = true
            controlsVisible = false
        }
    }


    val activity = remember(context) { context.findActivity() }

    // 亮度/音量改成两侧图标自己接上下滑，不再由整屏手势层代管
    val audioManager = remember(context) {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    var brightness by remember {
        mutableFloatStateOf(
            runCatching {
                activity?.window?.attributes?.screenBrightness?.takeIf { it > 0f }
                    ?: (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f)
            }.getOrDefault(0.6f)
        )
    }
    var mediaVolume by remember {
        mutableFloatStateOf(
            runCatching {
                val max = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8).toFloat() / max
            }.getOrDefault(0.5f)
        )
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun applyOrientation(landscape: Boolean) {
        activity?.requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // 拿到首帧尺寸后按片子自己的比例转屏：竖片子竖着看，横片子横着看
    LaunchedEffect(videoAspect, manualLandscape) {
        val aspect = videoAspect ?: return@LaunchedEffect
        if (manualLandscape != null) return@LaunchedEffect
        val wantLandscape = aspect > 1f
        if (wantLandscape != isLandscape) applyOrientation(wantLandscape)
    }

    // 控件常显：以前 3 秒自动收起，结果拖进度条拖到一半控件自己消失、系统栏也跟着藏，
    // 用户手一抬就点不到、拖不动。沉浸式只留"系统栏藏起来"，控件不再自动消失。

    // 控件收起时连系统状态栏一起隐藏，真正沉浸（横竖屏一致）。
    // 换成 WindowInsetsController + BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE：
    // 老的 systemUiVisibility 在部分机器上会变成"第一次触摸只负责把导航栏唤出来"，
    // 表现就是沉浸式里点屏幕没反应、点不到暂停。这版也顺手把恢复路径收进 onDispose。
    DisposableEffect(immersive) {
        val act = activity ?: return@DisposableEffect onDispose { }
        val wic = androidx.core.view.WindowCompat.getInsetsController(act.window, act.window.decorView)
        wic.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) {
            wic.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            // 退出沉浸（以及首次进页面）就把状态栏和导航栏放回来
            wic.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            wic.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    LaunchedEffect(mv.id, url, audioUrl) {
        if (url == null) return@LaunchedEffect
        // 切画质会把 url 换掉、这条 effect 重跑：先从「同一个实例」上读位置再重挂，
        // 不再 release 重建 —— 实例所有权在 VideoEngine（0.16.2）
        val resumeMs = player?.currentPosition?.takeIf { it > 0L } ?: startMs.coerceAtLeast(0L)
        val exo = VideoEngine.setSource(
            context = context,
            owner = VideoEngine.OWNER_MV,
            url = url,
            audioUrl = audioUrl,
            headers = headers,
            startMs = resumeMs,
            repeatOne = false,
        )
        playWhenReady = true
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // 外部（缓冲、系统打断）改了播放态，图标跟着走，别和真实状态对不上
                playWhenReady = isPlaying
                // 真的播起来了就把错误条收掉：3.2s 超时判定先判死、播放器随后自己救活的情况，
                // 以前错误条会一直压在画面上（画面在播，中间却写着「这条播不动」）
                if (isPlaying) playbackError = null
                // 暂停就把控件和状态栏放出来，别让人找不到按钮
                if (!isPlaying) {
                    controlsVisible = true
                    lastAction = System.currentTimeMillis()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_ENDED) {
                    // 播完那一下按「播放设置」办：重播 > 自动连播 > 播完暂停
                    when {
                        social.repeat -> {
                            exo.seekTo(0)
                            exo.play()
                            YLog.i("mv", "播完 -> 重播当前")
                        }
                        social.autoNext -> {
                            YLog.i("mv", "播完 -> 自动连播")
                            socialActions.onAutoNext()
                        }
                        social.pauseAtEnd -> {
                            playWhenReady = false
                            YLog.i("mv", "播完 -> 暂停")
                        }
                    }
                }
                YLog.i(
                    "mv",
                    "state=" + when (state) {
                        androidx.media3.common.Player.STATE_IDLE -> "IDLE"
                        androidx.media3.common.Player.STATE_BUFFERING -> "BUFFERING"
                        androidx.media3.common.Player.STATE_READY -> "READY"
                        androidx.media3.common.Player.STATE_ENDED -> "ENDED"
                        else -> state.toString()
                    } + " loading=${exo.isLoading} buffered=${exo.bufferedPosition}"
                )
                if (state == androidx.media3.common.Player.STATE_READY) {
                    Bus.publish(
                        Topic.VIDEO_STREAM,
                        VideoStreamPayload(mv.id, "ready", label = quality),
                        from = "mv",
                    )
                }
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val aspect = videoSize.width.toFloat() / videoSize.height
                    videoAspect = aspect
                    YLog.i("mv", "视频尺寸 ${videoSize.width}x${videoSize.height}，比例 ${"%.2f".format(aspect)}")
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                YLog.w("mv", "解码/取流失败 ${error.errorCodeName}: ${error.message}")
                Bus.publish(
                    Topic.VIDEO_STREAM,
                    VideoStreamPayload(mv.id, "dead", reason = error.errorCodeName),
                    from = "mv",
                )
                // 先换节点试一次；换不了才把错误摆到界面上
                if (onFailoverPlayback()) return
                playbackError = error.errorCodeName
                // 换档失败要退回原来那档；初始就失败由 VM 判断有没有可退的
                onQualityFailed()
            }
        })
        player = exo
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "-"
        YLog.i("mv", "视频页开播 ${mv.id} host=$host 视频+${if (audioUrl.isNullOrBlank()) "单路" else "音轨合流"} url=${url.take(150)}")
    }

    // 进度条刷新：播放中每 300ms 取一次位置，暂停时也刷，拖完之后才能对得上
    LaunchedEffect(mv.id, url, audioUrl) {
        while (true) {
            player?.let {
                if (it.playbackState != androidx.media3.common.Player.STATE_IDLE) {
                    posMs = it.currentPosition.coerceAtLeast(0L)
                    durMs = it.duration.coerceAtLeast(0L)
                }
            }
            kotlinx.coroutines.delay(300)
        }
    }

    // 位置回传：每秒一次，退出时由下面的 onDispose 再补一次。
    // 视频流和历史里存的进度就是这个数，不写的话点历史只能从头来。
    val onProgressNow = androidx.compose.runtime.rememberUpdatedState(onProgress)
    LaunchedEffect(mv.id, url, audioUrl) {
        while (true) {
            player?.let { p ->
                if (p.playbackState != androidx.media3.common.Player.STATE_IDLE) {
                    onProgressNow.value(p.currentPosition.coerceAtLeast(0L))
                }
            }
            kotlinx.coroutines.delay(1_000)
        }
    }

    // 运行中卡死监控（B11-a）：起播探针只管「进 READY 之前」，播到一半掉进 BUFFERING、
    // 位置不动时它管不到，全屏页就会一直耗着不换节点（视频流那边早有这段，这边一直没有）。
    // 判据与视频流完全一致：在播、3 秒位置没动、buffered 只剩不到 1.5 秒、不在片尾、且 READY 过。
    LaunchedEffect(mv.id, url, audioUrl) {
        var lastPos = -1L
        var stuckMs = 0L
        var armed = false
        var tries = 0
        while (true) {
            kotlinx.coroutines.delay(500)
            val p = player ?: continue
            if (p.playbackState == androidx.media3.common.Player.STATE_READY) armed = true
            val now = p.currentPosition
            val buf = p.bufferedPosition
            val playing = p.isPlaying ||
                p.playbackState == androidx.media3.common.Player.STATE_BUFFERING
            if (!armed || !playing) {
                stuckMs = 0L
                lastPos = now
                continue
            }
            if (kotlin.math.abs(now - lastPos) < 150L) stuckMs += 500 else stuckMs = 0L
            lastPos = now
            val dur = p.duration
            val atEnd = (dur > 0L && now >= dur - 1_000L) ||
                p.playbackState == androidx.media3.common.Player.STATE_ENDED
            // 刚 seek 完 buffer 落在播放点后面 = 正在补数据，不是卡死（0.16.2 踩过）
            val refilling = buf <= now
            val thin = !refilling && buf - now < 1_500L
            val ready = p.playbackState == androidx.media3.common.Player.STATE_READY
            if (stuckMs >= 3_000L && thin && !atEnd && ready && tries < 3) {
                tries++
                stuckMs = 0L
                YLog.w("mv", "运行中卡死（位置不动 ${stuckMs}ms，buffered=$buf pos=$now）-> 换节点 第 $tries 次")
                if (onFailoverPlayback()) {
                    // 换节点会重建实例，这一轮等着重新武装
                    armed = false
                } else {
                    YLog.w("mv", "没有备份节点可换，保持现状不打断用户")
                    break
                }
            }
        }
    }

    // 倍速：重建播放器（换节点/换档/重试）后要把当前倍速接上，不然会被重置成 1x
    LaunchedEffect(playbackSpeed, url, audioUrl) {
        PlaybackHub.setSpeed(playbackSpeed)
    }

    // 和视频流同一套判断：直链到手但 CDN 不下数据时会一直 BUFFERING，9 秒还起不来就换节点
    LaunchedEffect(mv.id, url, audioUrl) {
        if (url == null) return@LaunchedEffect
        // 原来一刀切「5 秒没 READY 就判死」：1080P 软解 + seek 到 44 秒时 buffered 已经 42 秒、
        // 明明在进数据也被判死，还连带把画质往下退。改成「看它到底有没有在进字节」：
        // 每 200ms 对一次 buffered，涨就续命（最多 10 秒），连续 3 秒不涨才真判死。
        val p0 = player ?: return@LaunchedEffect
        var waited = 0L
        var lastBuf = -1L
        var stall = 0L
        while (waited < 10_000L) {
            kotlinx.coroutines.delay(200)
            waited += 200
            val p = player ?: return@LaunchedEffect
            if (p.playbackState == androidx.media3.common.Player.STATE_READY) return@LaunchedEffect
            val buf = p.bufferedPosition
            if (buf > lastBuf) { stall = 0L } else { stall += 200 }
            lastBuf = buf
            if (stall >= 3_000L && buf <= 0L) break
        }
        val p = player ?: return@LaunchedEffect
        if (p.playbackState != androidx.media3.common.Player.STATE_READY && p.bufferedPosition <= 0L) {
            YLog.w("mv", "$waited ms 没起来 state=${p.playbackState} buffered=${p.bufferedPosition}")
            if (!onFailoverPlayback()) playbackError = "起不来"
        }
    }

    // 退出播放器（关闭按钮 / 返回手势 / 页面被销毁）都要把屏幕摆回竖屏。
    // 以前只进不改：横屏片子播完关掉，activity 还停在 SENSOR_LANDSCAPE，
    // 人就横着用整个 App，得手动转回来。
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    DisposableEffect(mv.id) {
        onDispose {
            // 退出 / 切 P / 换 url 重建播放器：先把最后的位置交回去，再放掉实例
            player?.let { p ->
                if (p.playbackState != androidx.media3.common.Player.STATE_IDLE) {
                    onProgressNow.value(p.currentPosition.coerceAtLeast(0L))
                }
            }
            // 实例不 release（feed 还要用），只把自己这个 PlayerView 随组合销毁摘掉
            player = null
        }
    }


    LaunchedEffect(social.timerMin) {
        if (social.timerMin > 0) {
            kotlinx.coroutines.delay(social.timerMin * 60_000L)
            player?.pause()
            playWhenReady = false
            YLog.i("mv", "定时关闭 ${social.timerMin} 分钟到点 -> 暂停")
            socialActions.onTimerUp()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // 任何一次按下都算「有人在用」：立刻退出沉浸、把 3 秒计时重置到这一刻。
            // 以前只有点按钮/拖进度条才算互动，摸一下画面不算，于是「刚摸完就自己进沉浸」。
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    lastAction = System.currentTimeMillis()
                    if (immersive) {
                        immersive = false
                        controlsVisible = true
                    }
                }
            },
    ) {
        player?.let { exo ->
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setPlayer(exo)
                    }
                },
                update = { view ->
                    view.setPlayer(exo)
                    view.resizeMode = when (effectiveScale) {
                        com.yanchi.music.data.model.VideoScale.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        com.yanchi.music.data.model.VideoScale.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
            )
            // 长按 2 倍速时的角标（松手即消失）
            if (speedHint) {
                Text(
                    "2× 倍速播放中",
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 13.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 54.dp)
                        .background(
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f),
                            RoundedCornerShape(999.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }

            // 手势层只留两件事：①在同一位置按下+抬起 = 暂停/播放（沉浸态里先唤回控件）
            // ②横向拖动 = 相对 seek。亮度/音量不在这里，改由两侧图标自己接上下滑。
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(mv.id, durMs) {
                        coroutineScope {
                            val slopPx = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val canScrub = durMs > 0L
                                val base = exo.currentPosition
                                var dx = 0f
                                var moved = false
                                var dragged = false
                                var longFired = false
                                var longCancelled = false
                                // 这一手势里进过 2 倍速：松手后不算单击（否则 2x 一闪就暂停）
                                var longDone = false
                                // 长按 2 倍速：独立协程计时，不塞进 awaitPointerEvent 的循环。
                                // 计时从 420ms 收到 320ms：真机上 420 太靠后，手指按够一秒只剩半秒在 2x；
                                // 取消阈值从 1 倍 slop 放宽到 2 倍 —— 手指按屏几乎不可能完全不动，
                                // 用 slop 判会大量「按了半天没反应」（念澄说的「被吞了」）。
                                val longSlop = slopPx * 2f
                                val longJob = launch {
                                    delay(320)
                                    if (!longCancelled && !dragged &&
                                        exo.playbackState != androidx.media3.common.Player.STATE_IDLE
                                    ) {
                                        longFired = true
                                        longDone = true
                                        PlaybackHub.setSpeed(2f)
                                        speedHint = true
                                        YLog.i("mv", "长按，2 倍速")
                                    }
                                }
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    val dy = ch.position.y - down.position.y
                                    dx = ch.position.x - down.position.x
                                    if (!moved && (abs(dx) > slopPx || abs(dy) > slopPx)) moved = true
                                    if (!longFired && !longCancelled && (abs(dx) > longSlop || abs(dy) > longSlop)) {
                                        longCancelled = true
                                        longJob.cancel()
                                        YLog.i("mv", "长按 2 倍速被打断（位移 ${abs(dx)}/${abs(dy)}）")
                                    }
                                    // 已经进 2 倍速就吃掉事件，别让外层手势拿这一下当点击/拖动
                                    if (longFired) ch.consume()
                                    if (!ch.pressed) break
                                    // 直播（durMs<=0）不接相对拖动；竖向位移大于横向时也不抢
                                    if (canScrub && !longFired && abs(dx) > slopPx * 1.2f && abs(dx) > abs(dy)) {
                                        dragged = true
                                        scrubMs = snapMs(
                                            base + scrubDeltaMs(dx, size.width.toFloat(), durMs),
                                            1000L, durMs,
                                        )
                                        ch.consume()
                                    }
                                }
                                longJob.cancel()
                                if (longFired) {
                                    PlaybackHub.setSpeed(playbackSpeed)
                                    speedHint = false
                                    YLog.i("mv", "松手，回 ${playbackSpeed} 倍速")
                                }
                                if (dragged) {
                                    scrubMs?.let { target ->
                                        PlaybackHub.seekTo(target)
                                        posMs = target
                                        positionTick++
                                        YLog.i("mv", "横向拖动 -> ${target}ms（相对 ${target - base}ms）")
                                    }
                                    scrubMs = null
                                    lastAction = System.currentTimeMillis()
                                } else if (!moved && !longDone) {
                                    // 按下与抬起都在原位（位移不过 slop）才算「点」，竖滑不算
                                    lastAction = System.currentTimeMillis()
                                    if (immersive) {
                                        immersive = false
                                        controlsVisible = true
                                    } else {
                                        playWhenReady = !playWhenReady
                                        if (playWhenReady) PlaybackHub.play() else PlaybackHub.pause()
                                        positionTick++
                                    }
                                }
                            }
                        }
                    },
            )

            // 拖动中的时间胶囊，和底部进度条同一条时间轴
            scrubMs?.let { target ->
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        "${com.yanchi.music.ui.format.formatPlayTime(target)} / " +
                            com.yanchi.music.ui.format.formatPlayTime(durMs),
                        fontSize = 13.sp,
                        color = Color.White,
                    )
                }
            }

            com.yanchi.music.ui.screens.mv.DanmakuOverlay(
                cues = social.danmaku,
                positionProvider = { player?.currentPosition ?: 0L },
                playingProvider = { playWhenReady && player?.isPlaying == true },
                enabled = social.danmakuOn,
                opacity = social.danmakuOpacity,
                area = social.danmakuArea,
                sizeLevel = social.danmakuSize,
                speedLevel = social.danmakuSpeed,
            emoteRev = social.emoteRev,
            platform = social.platform,
                modifier = Modifier.fillMaxSize().padding(top = 40.dp, bottom = 120.dp),
            )

            if (controlsVisible) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0x33000000))
                        .clickable {
                            playWhenReady = !playWhenReady
                            if (playWhenReady) PlaybackHub.play() else PlaybackHub.pause()
                            positionTick++
                            lastAction = System.currentTimeMillis()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playWhenReady) "暂停" else "播放",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
                // 两侧图标本身可上下滑：左亮度、右音量，各自独立，不再挂在整屏手势层上
                EdgeDrag(
                    icon = Icons.Rounded.BrightnessMedium,
                    name = "亮度",
                    percent = (brightness * 100).roundToInt(),
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
                    onDelta = { frac ->
                        brightness = (brightness + frac).coerceIn(0.02f, 1f)
                        runCatching {
                            activity?.window?.let { w ->
                                w.attributes = w.attributes.apply { screenBrightness = brightness }
                            }
                        }
                    },
                )
                EdgeDrag(
                    icon = Icons.Rounded.VolumeUp,
                    name = "音量",
                    percent = (mediaVolume * 100).roundToInt(),
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
                    onDelta = { frac ->
                        mediaVolume = (mediaVolume + frac).coerceIn(0f, 1f)
                        val max = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                        runCatching {
                            audioManager?.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                (mediaVolume * max).roundToInt(),
                                0,
                            )
                        }
                    },
                )
            }
        }

        if (url == null || loading) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (loading) "正在取这支 MV 的直链…" else "直链还没到手",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }

        // 底部：进度条 + 一排功能入口。画质/倍速/后台播放都收在这条里，
        // 顶栏只留标题、节点和旋转——节点是"这条流的来源"，本来就不该跟画质混在一起
        if (controlsVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xC0000000)),
                        )
                    )
                    .navigationBarsPadding()
                    .padding(start = 14.dp, end = 14.dp, top = 30.dp, bottom = 6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionChip(
                        icon = Icons.Rounded.Forum,
                        label = if (social.commentCount > 0) "${social.commentCount} 条评论" else "评论",
                        onClick = {
                            socialActions.onOpenComments()
                            lastAction = System.currentTimeMillis()
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    ActionChip(
                        icon = Icons.Rounded.Forum,
                        label = if (social.danmakuOn) "弹幕 开" else "弹幕 关",
                        active = social.danmakuOn,
                        onClick = {
                            socialActions.onToggleDanmaku()
                            lastAction = System.currentTimeMillis()
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    ActionChip(
                        icon = Icons.Rounded.Settings,
                        label = "设置",
                        onClick = {
                            settingsPanel = true
                            lastAction = System.currentTimeMillis()
                        },
                    )
                }
                PlayerSeekBar(
                    // 横向拖动时进度条跟着手指走（以前只有中间那个时间气泡在动）
                    positionMs = scrubMs ?: posMs,
                    durationMs = durMs,
                    onSeek = { target ->
                        PlaybackHub.seekTo(target)
                        posMs = target
                        positionTick++
                        lastAction = System.currentTimeMillis()
                    },
                    // 拖的过程中就一直在刷新计时，否则拖到一半控件自己收起来
                    onInteract = { lastAction = System.currentTimeMillis() },
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            player?.let {
                                playWhenReady = !playWhenReady
                                it.playWhenReady = playWhenReady
                                positionTick++
                                lastAction = System.currentTimeMillis()
                            }
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            if (playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playWhenReady) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    if (variants.size > 1) {
                        Box {
                            Text(
                                text = quality.ifBlank { "画质" },
                                fontSize = 11.sp,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0x66000000))
                                    .clickable {
                                        qualitySheet = true
                                        lastAction = System.currentTimeMillis()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                            DropdownMenu(
                                expanded = qualitySheet,
                                onDismissRequest = { qualitySheet = false },
                            ) {
                                variants.forEach { v ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(v.label + if (v.label == quality) " · 当前" else "")
                                        },
                                        onClick = {
                                            qualitySheet = false
                                            // 记住这次选的档位，这条视频不用下次再从最高档开始（B14）
                                            if (com.yanchi.music.data.local.VideoPlayPrefs.rememberQuality()) {
                                                com.yanchi.music.data.local.VideoPlayPrefs.setQualityLabel(v.label)
                                            }
                                            onPickQuality(v)
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    if (pages.size > 1) {
                        Box {
                            Text(
                                text = "P$pageIndex/${pages.size}",
                                fontSize = 11.sp,
                                color = if (pageIndex > 1) Palette.Amber else Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0x66000000))
                                    .clickable {
                                        pageSheet = true
                                        lastAction = System.currentTimeMillis()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                            DropdownMenu(
                                expanded = pageSheet,
                                onDismissRequest = { pageSheet = false },
                            ) {
                                pages.forEach { p ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "P${p.page} " + p.part.ifBlank { "第 ${p.page} 段" } +
                                                    if (p.page == pageIndex) " · 当前" else "",
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            pageSheet = false
                                            if (p.page != pageIndex) onPickPage(p)
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Box {
                        Text(
                            text = if (playbackSpeed == 1f) "倍速" else trimSpeed(playbackSpeed) + "x",
                            fontSize = 11.sp,
                            color = if (playbackSpeed == 1f) Color.White else Palette.Amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x66000000))
                                .clickable {
                                    speedSheet = true
                                    lastAction = System.currentTimeMillis()
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                        DropdownMenu(
                            expanded = speedSheet,
                            onDismissRequest = { speedSheet = false },
                        ) {
                            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v ->
                                DropdownMenuItem(
                                    text = {
                                        Text(trimSpeed(v) + "x" + if (v == playbackSpeed) " · 当前" else "")
                                    },
                                    onClick = {
                                        speedSheet = false
                                        playbackSpeed = v
                                        com.yanchi.music.data.local.VideoPlayPrefs.setSpeed(v)
                                        PlaybackHub.setSpeed(v)
                                        lastAction = System.currentTimeMillis()
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    // 视窗：铺满 / 适应 / 拉伸 可调，点一下换下一档（挪到最右，和后台播放换了位）
                    Text(
                        text = if (scaleMode == com.yanchi.music.data.model.VideoScale.AUTO) {
                            "视窗 自动·" + effectiveScale.label
                        } else {
                            "视窗 " + scaleMode.label
                        },
                        fontSize = 11.sp,
                        color = if (scaleMode == com.yanchi.music.data.model.VideoScale.AUTO) Color.White else Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x66000000))
                            .clickable {
                                val next = scaleMode.next()
                                scaleMode = next
                                com.yanchi.music.data.local.VideoViewPrefs.setScale(next)
                                lastAction = System.currentTimeMillis()
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }

        playbackError?.let { err ->
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "这条播不动（$err）",
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.8f),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "重试",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Palette.Amber)
                        .clickable {
                            playbackError = null
                            onRetryPlay()
                        }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        if (controlsVisible) {
        // 顶部标题条：黑底半透明，免得压在亮画面上看不清
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x99000000))
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "关闭", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = mv.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        val src = com.yanchi.music.ui.sourceLabel(mv.sourceId)
                        if (mv.author.isNotBlank()) append(mv.author).append(" · ")
                        append(src)
                        val q = quality.removePrefix("抖音 ").trim()
                        if (q.isNotBlank()) append(" · ").append(q)
                    },
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (nodes.size > 1) {
                Box {
                    Text(
                        text = "节点",
                        fontSize = 11.sp,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x66000000))
                            .clickable {
                                nodeSheet = true
                                lastAction = System.currentTimeMillis()
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                    DropdownMenu(
                        expanded = nodeSheet,
                        onDismissRequest = { nodeSheet = false },
                    ) {
                        nodes.forEachIndexed { i, u ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "节点 ${i + 1} · " + (runCatching { java.net.URI(u).host }.getOrNull() ?: u) +
                                            if (u == url) " · 当前" else "",
                                        fontSize = 12.sp,
                                    )
                                },
                                onClick = {
                                    nodeSheet = false
                                    if (u != url) onPickNode(u)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            IconButton(
                onClick = {
                    val target = !isLandscape
                    manualLandscape = target
                    applyOrientation(target)
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ScreenRotation,
                    contentDescription = if (isLandscape) "转成竖屏" else "转成横屏",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = {
                    // 进沉浸：藏系统栏 + 收控件；再点一次（或点画面）回来
                    immersive = !immersive
                    controlsVisible = !immersive
                    lastAction = System.currentTimeMillis()
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = if (immersive) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (immersive) "退出沉浸" else "进入沉浸",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
        }
        }
        // 沉浸态里控件全收，给一个「轻点任意处退出沉浸」的提示，免得人以为卡住
        if (immersive) {
            androidx.compose.animation.AnimatedVisibility(
                visible = immersive,
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut(),
            ) {
                Text(
                    text = "轻点屏幕退出沉浸",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x66000000))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        if (social.commentsOpen) {
            CommentsPanel(
                // 横屏时右侧抽屉，左边留画面（0.16.3）
                side = isLandscape,
                comments = social.comments,
                loading = social.commentsLoading,
                error = social.commentsError,
                count = social.commentCount,
                platform = social.platform,
                onClose = { socialActions.onCloseComments() },
                moreLoading = social.commentsMore,
                hasMore = social.commentsHasMore,
                replies = social.replies,
                repliesLoading = social.repliesLoading,
                emoteRev = social.emoteRev,
                onLoadMore = { socialActions.onLoadMoreComments() },
                onLoadReplies = { socialActions.onLoadReplies(it) },
                onCollapseReplies = { socialActions.onCollapseReplies(it) },
                onOpenUser = { socialActions.onOpenUser(it) },
            )
        }
        if (settingsPanel) {
            VideoSettingsPanel(
                side = isLandscape,
                danmakuOn = social.danmakuOn,
                danmakuOpacity = social.danmakuOpacity,
                danmakuArea = social.danmakuArea,
                danmakuSize = social.danmakuSize,
                danmakuSpeed = social.danmakuSpeed,
                onToggleDanmaku = { socialActions.onToggleDanmaku() },
                onOpacity = { socialActions.onDanmakuOpacity(it) },
                onArea = { socialActions.onDanmakuArea(it) },
                onSize = { socialActions.onDanmakuSize(it) },
                onSpeed = { socialActions.onDanmakuSpeed(it) },
                onClose = { settingsPanel = false },
                timerMin = social.timerMin,
                autoNext = social.autoNext,
                repeat = social.repeat,
                pauseAtEnd = social.pauseAtEnd,
                bgAudio = social.bgAudio,
                autoRotate = social.autoRotate,
                onTimer = { socialActions.onTimer(it) },
                onEndAction = { a, b, c -> socialActions.onEndAction(a, b, c) },
                onBgAudio = { socialActions.onBgAudio() },
                onAutoRotate = { socialActions.onAutoRotate(it) },
                onOpenBus = { settingsPanel = false; busOpen = true },
            )
        }
        if (busOpen) {
            BusDebugPanel(
                onClose = { busOpen = false },
                side = isLandscape,
            )
        }
    }
}

/**
 * 两侧的亮度/音量控件：图标和百分比常驻，在它身上上下滑就调值。
 *
 * 以前整屏有一层 MediaGestureLayer，左右边缘竖滑改亮度/音量；那样会跟「点画面暂停、
 * 上下滑翻页、横向拖动 seek」抢手势。现在只让这两个图标自己接手势，屏幕中间保持干净。
 */
@Composable
private fun EdgeDrag(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    name: String,
    percent: Int,
    modifier: Modifier = Modifier,
    /** 每次位移给出的比例（正数 = 往右/上滑动带来的增量） */
    onDelta: (Float) -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        .let { with(density) { it.dp.toPx() } }
    Column(
        modifier
            .width(58.dp)
            .pointerInput(screenH) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var lastY = down.position.y
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val dy = ch.position.y - lastY
                        lastY = ch.position.y
                        if (!moved && abs(ch.position.y - down.position.y) > 12f) moved = true
                        if (moved) {
                            onDelta(-dy / screenH * 1.2f)
                            ch.consume()
                        }
                    }
                }
            }
            .clip(RoundedCornerShape(50))
            .background(Color(0x33000000))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, "$name 上下滑", tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(4.dp))
        Text("$name $percent%", color = Color.White.copy(alpha = 0.7f), fontSize = 9.sp)
    }
}

@Composable
private fun ActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) Palette.Amber else Color(0x66000000))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}

/** 1.0 -> "1"、1.25 -> "1.25" */
private fun trimSpeed(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().trimEnd('0')

/** Compose 的 LocalContext 可能被包一层，找真正的 Activity 才能改方向 */
private fun Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
