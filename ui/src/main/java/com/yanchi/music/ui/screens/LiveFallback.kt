package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil3.compose.AsyncImage
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.WebCookieBridge
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.model.LiveRoom

/**
 * 语音房舞台：大封面压暗 + 圆形头像 + 主播名 + 静音开关。
 *
 * 刻意不画频谱/波形：拿不到真实音量数据，画一个假跳动的条就是编造。
 * 底下一行小字说明「画面是站方占位图」，免得用户以为是自己这边没加载出画面。
 */
@Composable
internal fun VoiceStage(room: LiveRoom, muted: Boolean, onMute: (Boolean) -> Unit) {
    val cover = room.cover.ifBlank { room.avatar }
    val face = room.avatar.ifBlank { cover }
    Box(Modifier.fillMaxSize()) {
        if (cover.isNotBlank()) {
            AsyncImage(
                model = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color(0xB3000000), Color(0xD9000000), Color(0xF5000000)),
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (face.isNotBlank()) {
                AsyncImage(
                    model = face,
                    contentDescription = null,
                    modifier = Modifier.size(132.dp).clip(CircleShape)
                        .border(2.dp, Color(0xFFFF6A1A), CircleShape),
                    contentScale = ContentScale.Crop,
                )
            }
            if (room.anchor.isNotBlank()) {
                Text(
                    room.anchor, color = Color.White, fontSize = 18.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            if (room.title.isNotBlank()) {
                Text(
                    room.title, color = Color(0xB3FFFFFF), fontSize = 12.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                "语音直播 · 只有声音",
                color = Color(0xFFFF6A1A), fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (room.online > 0L) {
                Text(
                    "${compactCount(room.online)} 人气",
                    color = Color(0x80FFFFFF), fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(
                Modifier.padding(top = 22.dp)
                    .background(Color(0x33FFFFFF), RoundedCornerShape(999.dp))
                    .clickable { onMute(!muted) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    if (muted) "已静音" else "正在播放",
                    color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.padding(start = 7.dp),
                )
            }
        }
        Text(
            "画面是站方给的占位图，这个房间本身只有声音",
            color = Color(0x66FFFFFF), fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = 84.dp),
        )
    }
}
/**
 * 站方网页兜底。桌面 UA + 把登录态 Cookie 带过去。
 * 它不负责「播得好」——只保证点进直播间看得见东西，不是空白页或报错框。
 *
 * **这个 WebView 和「常驻签名 WebView」是两个完全不同的实例**（念澄 2026-12-28 特意问过）：
 * 签名那边走 `HiddenShell.makeWeb()` 自己建、`HiddenShell.cleanup()` 自己销毁，
 * 这里就地 `WebView(ctx)` 新建、离开时只销毁这一个。`destroy()` 只作用于本实例，
 * 同进程其它 WebView（签名池里正在跑的那个）不受影响 —— 它们共享的只有 cookie 存储和
 * Chromium 进程，实例生命周期各自独立。**所以这里销毁不会把你常驻的签名 WebView 弄死。**
 * 唯一会互相影响的是 `WebView.pauseTimers()`（那是进程级全局开关），所以这里**刻意不用它**。
 */
@Composable
internal fun WebFallback(room: LiveRoom) {
    var status by remember(room.id) { mutableStateOf("正在打开 ${room.anchor} 的直播间…") }
    // 地址问源要，界面不按 sourceId 拼：拼 URL 是站点自己的事（LiveSource.webUrl）
    val url = remember(room.id, room.sourceId) { LiveHub.webUrl(room) }
    if (url.isBlank()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "这个源没有网页地址可回落（${room.sourceId}）",
                color = Color(0xFFD6D6DA), fontSize = 13.sp,
            )
        }
        return
    }

    // 当前这个 WebView 的引用：生命周期暂停、销毁都要它
    var wvRef by remember(room.id) { mutableStateOf<WebView?>(null) }

    // 页面被盖住/App 退后台时把 WebView 的渲染和媒体暂停：
    // 网页里的 <video> 不会因为「看不见了」自己停，这是「退出后还有声音」的另一半来源
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(life, room.id) {
        val obs = LifecycleEventObserver { _, e ->
            val wv = wvRef ?: return@LifecycleEventObserver
            when (e) {
                Lifecycle.Event.ON_PAUSE -> {
                    runCatching { wv.onPause() }
                    YLog.i("live", "直播间网页随页面暂停 ${room.id}")
                }
                Lifecycle.Event.ON_RESUME -> runCatching { wv.onResume() }
                else -> Unit
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    Box(Modifier.fillMaxSize()) {
        // key(room.id)：换一个房间必须重建 WebView 实例。
        // 不加 key 时 AndroidView 会按位置复用上一个实例，新房间的 loadUrl 根本不会执行 ——
        // 连续点进三四个房间时画面停在第一个、声音却可能有两个在响，就是这么来的。
        key(room.id) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                // 离开时必须真的停：WebView 里的 <video> 不会因为「看不见了」自己停。
                // 而且 Android 上 destroy() **不保证**停掉已经起来的 MediaPlayer，
                // 所以顺序是「让页面自己 pause + 摘 src → about:blank → onPause → destroy」，
                // 每一步失败都写日志，不再用无声的 runCatching 吞掉（0.24.0 之前吞了，出问题查不到）。
                onRelease = { wv ->
                    wvRef = null
                    runCatching {
                        wv.evaluateJavascript(
                            "(function(){try{document.querySelectorAll('video,audio').forEach(" +
                                "function(m){try{m.pause();m.muted=true;m.removeAttribute('src');" +
                                "if(m.load)m.load();}catch(e){}});}catch(e){}})()",
                            null,
                        )
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.onPause()
                        wv.removeAllViews()
                        wv.destroy()
                        YLog.i("live", "直播间网页已销毁 ${room.id}")
                    }.onFailure { e ->
                        YLog.w("live", "直播间网页销毁失败 ${room.id}：${e.javaClass.simpleName} ${e.message}")
                    }
                },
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
                        // 有登录态就带过去：不带只能看低画质，斗鱼连弹幕都发不了。
                        // **按「可注册域」整站推**，不按精确 host：斗鱼的登录 Cookie 落在
                        // `passport.douyu.com`，直播间页在 `www.douyu.com`，只按精确 host 写
                        // 等于一条都没带过去（这就是 L12「网页兜底 Cookie 域传递」）。
                        val pushed = WebCookieBridge.push(cm, CookieStore.allEntries(), url)
                        if (pushed.isEmpty()) {
                            YLog.i("live", "直播间网页无登录态可带 ${android.net.Uri.parse(url).host}")
                        } else {
                            YLog.i(
                                "live",
                                "直播间网页带登录态 ${pushed.size} 条：" +
                                    pushed.map { it.name }.distinct().joinToString(","),
                            )
                        }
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
                        wvRef = this
                    }
                },
            )
        }
        if (status.isNotBlank()) {
            Text(
                status, color = Color(0xFFD6D6DA), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 74.dp),
            )
        }
    }
}
