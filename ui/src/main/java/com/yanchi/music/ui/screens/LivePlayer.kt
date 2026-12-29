package com.yanchi.music.ui.screens

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.yanchi.music.player.PlaybackHeaders
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveModes
import com.yanchi.music.data.model.LiveRoom

/**
 * 原生播放。`url` 变了只换流、不重建播放器实例。
 *
 * 同时负责**判「这是不是只有声音」**：拿 `currentTracks` 里有没有视频轨 + `videoSize.width`，
 * 判据抽在 [LiveModes.voiceOnly]，只在 `STATE_READY` 之后判（未就绪时 width 恒 0，会把真视频房误判）。
 */
@Composable
internal fun NativePlayer(
    url: String,
    format: String,
    headers: Map<String, String>,
    room: LiveRoom,
    muted: Boolean,
    inPip: Boolean = false,
    onMuteChange: (Boolean) -> Unit,
    onPlayerError: (String) -> Unit,
    /** 播起来了（STATE_READY）要把红字清掉。**必须和 [onPlayerError] 分开**：
     *  以前这里是 `cbErr.value("")`，共用同一个回调，于是每次播放成功都等于上报一次空错误，
     *  外层就会「第 N 次自动重取流」→ 再探测一次虎牙 CDN。播成功→重取→播成功→重取无限打转，
     *  几轮就把 IP 拉到 403 风控、线路全不通、只能走网页兜底黑屏。
     *  真机 20:54 日志里那条「第 1 次自动重取流：（原地址…）」冒号后为空，就是这个空串。 */
    onReady: () -> Unit,
    onVoiceOnly: (Boolean) -> Unit,
    /** 轻点画面：交给页面显隐控件。暂停不再靠点画面，见中间那颗播放键 */
    onTap: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val cbErr = rememberUpdatedState(onPlayerError)
    val cbReady = rememberUpdatedState(onReady)
    val cbVoice = rememberUpdatedState(onVoiceOnly)
    val cbTap = rememberUpdatedState(onTap)
    // 断流后先原地重建一次，不行再重新取流
    var localRetry by remember(url) { mutableStateOf(0) }
    // 用 MutableState 而不是 `by` 委托：listener 里要写它，捕获委托变量会拿到快照值
    val voiceState: MutableState<Boolean> = remember(url) { mutableStateOf(false) }

    // 直播暂停：直播没有进度、不能快进快退，media3 那套默认控件（进度条 / ±5·15 秒 / 上一集下一集 / 倍速）
    // 全是错的语义。这里关掉 useController，点画面自己切 playWhenReady，暂停时中间给一个播放图标。
    val pausedState = remember(url) { mutableStateOf(false) }

    // 播放器要跟取流用同一套头：虎牙 hs/tx.hls.huya.com 与 B 站直播 CDN 都校验 Referer，
    // 裸建的 ExoPlayer 一律 403 —— 界面就是「播放失败 ERROR_CODE_IO_BAD_HTTP_STATUS」。
    val exo = remember(headers) {
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx)
                    .setDataSourceFactory(PlaybackHeaders.createHttpFactory(headers, withCookie = true)),
            )
            .build().apply {
            // 直播不带进度，也不能被「上一首/下一首」这类操作影响
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_OFF
            setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            setHandleAudioBecomingNoisy(true)
        }
    }

    // 2026-12-30 念澄定的口径（改了这一段的语义）：
    //  - 设置里「直播自动小窗」开着 → 按 Home 变成系统小窗，画面继续；
    //  - 关着 → 不进小窗，但直播**留在后台继续放**（要的是听声音，不是掐掉）。
    // 所以这里不再在 ON_STOP 无条件 pause。0.24.1 加那句是为了修「退出直播间偶尔一直在后台播放」，
    // 而那件事的正确边界是「离开这一页就停」，由下面 `onDispose → exo.release()` 负责；
    // 把「App 进了后台」也当成「离开」，用户明确要后台播放时就会被静音。
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(life, exo) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) {
                YLog.i(
                    "live",
                    "退到后台：画中画开关=" +
                        (if (com.yanchi.music.data.local.PipPrefs.liveAuto()) "开" else "关") +
                        "，继续播（离开房间才停）",
                )
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    DisposableEffect(exo) {
        fun judge() {
            if (exo.playbackState != Player.STATE_READY) return
            val hasVideo = exo.currentTracks.groups.any {
                it.type == C.TRACK_TYPE_VIDEO && it.isSupported
            }
            val w = exo.videoSize.width
            val v = LiveModes.voiceOnly(hasVideo, w)
            if (v != voiceState.value) {
                voiceState.value = v
                cbVoice.value(v)
                YLog.i(
                    "live",
                    "画面判定 视频轨=$hasVideo 宽=$w → ${if (v) "只有声音（语音房）" else "正常画面"}",
                )
            }
        }

        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // 把整条 cause 链打出来：只有 errorCodeName 看不出是「HTTP 403」还是「连不上」，
                // 而这两种的修法完全不同（一个是头/身份，一个是网络）
                val chain = generateSequence(error.cause) { it.cause }
                    .take(4)
                    .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
                YLog.w("live", "原生播放出错 ${error.errorCodeName}(${error.errorCode}) $chain")
                // 第一次不惊动外层：重新取流会再向 CDN 打一次探测请求（虎牙同一条 m3u8
                // 被连拉几次就会被判风控 403），先原地用同一个地址重建一次 MediaSource。
                // 地址本身还新鲜时，这一步就能救回来。
                if (localRetry < 1) {
                    localRetry += 1
                    YLog.w("live", "同一地址原地重建一次（本地第 $localRetry 次），先不打 CDN")
                    return
                }
                cbErr.value("播放失败 ${error.errorCodeName}，可点右上角重试")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    cbReady.value()
                    judge()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) = judge()

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                pausedState.value = !playWhenReady
            }

            override fun onTracksChanged(tracks: Tracks) = judge()
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            // 先 stop 再 release：release 本身会停，但直播源的 HLS 分片请求还在队列里，
            // 先 stop 能立刻掐断，避免「退出后还有几百毫秒的声音」这种脏尾
            runCatching { exo.stop() }
            exo.release()
        }
    }
    // m3u8 明确按 HLS 处理：默认嗅探对带一堆参数的直播地址不稳
    LaunchedEffect(url, format, localRetry) {
        // m3u8 明确按 HLS 处理：默认嗅探对带一堆参数的直播地址不稳。
        // flv 走 ProgressiveMediaSource + FlvExtractor，mime 用字面量 "video/x-flv"：
        // media3 1.11.1 的 MimeTypes 里没有 FLV 的应用层常量（只有 FlvExtractor.sniff 按
        // 文件头 'FLV' 三字节认），写常量会编译不过。
        val mime = if (format == "flv") "video/x-flv" else MimeTypes.APPLICATION_M3U8
        YLog.i("live", "原生播放装载 $format ${url.take(80)}…")
        exo.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
        exo.prepare()
    }
    LaunchedEffect(muted) { exo.volume = if (muted) 0f else 1f }

    if (voiceState.value) {
        // 语音房：不挂 PlayerView。ExoPlayer 照样出声音（无 surface 时视频解码走占位，音频不受影响），
        // 这样也省掉那张 100×178 图铺满屏的糊。
        VoiceStage(room = room, muted = muted, onMute = onMuteChange)
    } else {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    PlayerView(c).apply {
                        // 关掉 media3 自带控件：它给的是点播语义（进度条、快进快退、上下集），直播全用不上
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setPlayer(exo)
                        // 轻点画面 = 显隐控件（抖音/B 站直播间的通用语义），暂停交给中间那颗播放键：
                        // 原来点一下画面就暂停，用户想收控件却把直播停了，还得再点一次。
                        setOnClickListener { cbTap.value() }
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                // 卸载时解绑：PlayerView 持有 surface 与 renderer，不放的话 release 之后
                // 它还会拖着一个空 surface 等下一帧
                onRelease = { v -> v.player = null },
                // 小窗里给 media3 自带控件（暂停/继续），大屏里仍用我们自己的播放键：
                // 小窗只有一块巴掌大的画面，自己画按钮既小又抢地方。
                update = { v -> v.setPlayer(exo); v.useController = inPip },
            )
            if (pausedState.value && !inPip) {
                Box(
                    Modifier.align(Alignment.Center).size(64.dp)
                        .background(Color(0x66000000), CircleShape)
                        .clickable {
                            exo.playWhenReady = true
                            YLog.i("live", "点播放键 -> 继续")
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow, "继续播放",
                        tint = Color.White, modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
    }
}
