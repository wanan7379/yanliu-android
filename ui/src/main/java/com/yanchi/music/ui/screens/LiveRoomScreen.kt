package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LivePlay

/**
 * 直播间。
 *
 * **两条路，按源能不能给直链自动选**（0.23.0 起）：
 *
 * 1. 原生：`LiveHub.play()` 拿到 `hls` 地址 → media3 `ExoPlayer` + `PlayerView`。
 *    B 站（`codec.base_url` 拼出来的 m3u8）与虎牙（`stream.hls.multiLine` 里探通的那条）走这条，
 *    画质档位、全屏、拖动都由 App 自己控制。
 * 2. 兜底：拿不到、或只给到 `flv`（media3 不吃）→ 回落站方网页（桌面 UA，移动版会拦「打开 App」）。
 *    斗鱼现在走这条，原因写在 `DouyuLiveSource` 头部：`getH5Play` 要页面自算的 `v`，没接通。
 *
 * 为什么直播另起一个 ExoPlayer 而不是复用主播放器：直播没有进度、没有队列，
 * 混进主播放器会把「正在听的歌」顶掉。这里开独立实例，退出就 release。
 */
@Composable
fun LiveRoomScreen(room: LiveRoom, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx.findActivity()

    var livePlay by remember(room.id) { mutableStateOf<LivePlay?>(null) }
    var qualityKey by remember(room.id) { mutableStateOf("") }
    var loading by remember(room.id) { mutableStateOf(true) }
    var note by remember(room.id) { mutableStateOf("正在取流…") }
    var reloadTick by remember(room.id) { mutableStateOf(0) }
    var fullscreen by remember { mutableStateOf(false) }
    // 播放器自己报的错（和「取不到地址」分开：一个是没地址，一个是地址播不动）
    var playerErr by remember(room.id) { mutableStateOf<String?>(null) }

    // 取流：进房一次、切档位一次、点重试一次
    LaunchedEffect(room.id, qualityKey, reloadTick) {
        loading = true
        playerErr = null
        note = "正在取流…"
        val p = runCatching { LiveHub.play(room.sourceId, room.id, qualityKey) }.getOrNull()
        livePlay = p
        loading = false
        note = when {
            p == null -> "这个源没给到直链，用站方网页播"
            !p.playable && p.format == "flv" -> "只给到 FLV，播放器不支持，用站方网页播"
            !p.playable -> "取到的地址不可播，用站方网页播"
            else -> ""
        }
    }

    val native = livePlay?.playable == true

    // 竖屏退出时把方向还原：这个页面被系统回收时也要还原，否则整机卡在横屏
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            native -> NativeSurface(
                url = livePlay!!.url,
                onPlayerError = { msg -> playerErr = msg },
            )

            // 兜底网页：只在确实没可播地址时才挂 WebView，别让它在后台白耗内存
            else -> WebFallback(room = room)
        }

        // 加载中：压在画面上的一层，不挡住已出的画面
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color(0xFFFF6A1A), strokeWidth = 2.dp)
                    Text("正在取流…", color = Color(0xFFD6D6DA), fontSize = 12.sp,
                        modifier = Modifier.padding(top = 10.dp))
                }
            }
        }

        if (!fullscreen) {
            Column(
                Modifier.fillMaxWidth().background(Color(0xCC101012)).statusBarsPadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack, "返回",
                            tint = Color.White, modifier = Modifier.size(22.dp),
                        )
                    }
                    Text(
                        text = buildString {
                            if (room.anchor.isNotBlank()) append("${room.anchor} · ")
                            append(room.title)
                            if (livePlay?.quality?.isNotBlank() == true) append("  ${livePlay!!.quality}")
                        },
                        color = Color(0xFFD6D6DA), fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                    // 画质：只有源真给了档位才出这个按钮，别摆一个点了没反应的
                    if (native && (livePlay?.qualities?.size ?: 0) > 1) {
                        QualityChips(
                            play = livePlay!!,
                            current = qualityKey,
                            onPick = { k -> if (k != qualityKey) qualityKey = k },
                        )
                    }
                    if (native) {
                        IconButton(
                            onClick = {
                                fullscreen = !fullscreen
                                activity?.requestedOrientation = if (fullscreen) {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                } else {
                                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                }
                            },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                "全屏", tint = Color.White, modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = { reloadTick += 1 },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, "重试", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
                val hint = playerErr ?: note
                if (hint.isNotBlank()) {
                    Text(
                        hint, color = Color(0xFFFF9A5A), fontSize = 11.sp,
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    )
                }
            }
        } else {
            // 全屏态：只留一个退出角标，其余交给画面
            IconButton(
                onClick = {
                    fullscreen = false
                    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                },
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().size(40.dp),
            ) {
                Icon(Icons.Rounded.FullscreenExit, "退出全屏", tint = Color.White)
            }
        }
    }
}

/** 原生播放面。url 变了就换流，不重建播放器实例 */
@Composable
private fun NativeSurface(url: String, onPlayerError: (String) -> Unit) {
    val ctx = LocalContext.current
    val exo = remember {
        ExoPlayer.Builder(ctx).build().apply {
            // 直播不带进度，也不能被「上一首/下一首」这类操作影响
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_OFF
            setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            setHandleAudioBecomingNoisy(true)
        }
    }
    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                YLog.w("live", "原生播放出错 ${error.errorCodeName} ${error.message}")
                onPlayerError("播放失败 ${error.errorCodeName}，可点右上角重试")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) onPlayerError("")
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            exo.release()
        }
    }
    // m3u8 明确按 HLS 处理：默认嗅探对带一堆参数的直播地址不稳
    LaunchedEffect(url) {
        YLog.i("live", "原生播放装载 ${url.take(90)}…")
        exo.setMediaItem(
            MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build(),
        )
        exo.prepare()
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            PlayerView(c).apply {
                useController = true
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setPlayer(exo)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        update = { v -> v.setPlayer(exo) },
    )
}

/** 档位胶囊：直播档位一般 2~4 个，横排就够，不弹窗 */
@Composable
private fun QualityChips(play: LivePlay, current: String, onPick: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        play.qualities.take(4).forEach { q ->
            val on = q.key == current || (current.isBlank() && q.label == play.quality)
            Text(
                q.label,
                color = if (on) Color(0xFF101012) else Color(0xFFD6D6DA),
                fontSize = 11.sp,
                modifier = Modifier
                    .background(
                        if (on) Color(0xFFFF6A1A) else Color(0x33FFFFFF),
                        RoundedCornerShape(999.dp),
                    )
                    .clickable { onPick(q.key) }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

/**
 * 站方网页兜底。这版和 0.22.x 那版一致：桌面 UA + 把登录态 Cookie 带过去。
 * 它不负责「播得好」——只保证点进直播间看得见东西，不是空白页或报错框。
 */
@Composable
private fun WebFallback(room: LiveRoom) {
    var status by remember(room.id) { mutableStateOf("正在打开 ${room.anchor} 的直播间…") }
    val url = remember(room.id) {
        when (room.sourceId) {
            "bilibili" -> "https://live.bilibili.com/${room.id}"
            "huya" -> "https://www.huya.com/${room.id}"
            "douyu" -> "https://www.douyu.com/${room.id}"
            else -> ""
        }
    }
    if (url.isBlank()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "这个直播间来自 ${room.sourceId}，还没有网页地址可回落",
                color = Color(0xFFD6D6DA), fontSize = 13.sp,
            )
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                @SuppressLint("SetJavaScriptEnabled")
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.loadsImagesAutomatically = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    // 桌面 UA：移动版会拦一层「打开 App」，桌面版直接是播放器
                    settings.userAgentString =
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    // 有登录态就带过去：不带只能看低画质，斗鱼连弹幕都发不了
                    val host = android.net.Uri.parse(url).host ?: ""
                    CookieStore.cookieFor(host)?.split(';')?.forEach { part ->
                        val kv = part.trim()
                        if (kv.contains('=')) cm.setCookie("https://$host/", kv)
                    }
                    cm.flush()
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                            YLog.i("live", "直播间网页打开 $u")
                        }

                        override fun onPageFinished(view: WebView, u: String?) {
                            status = ""
                            YLog.i("live", "直播间网页加载完成 $u")
                        }

                        override fun onReceivedError(
                            view: WebView, code: Int, desc: String?, failingUrl: String?,
                        ) {
                            status = "网页加载失败 $code $desc"
                            YLog.w("live", "直播间网页失败 $code $desc $failingUrl")
                        }
                    }
                    loadUrl(url)
                }
            },
        )
        if (status.isNotBlank()) {
            Text(
                status, color = Color(0xFFD6D6DA), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 74.dp),
            )
        }
    }
}
