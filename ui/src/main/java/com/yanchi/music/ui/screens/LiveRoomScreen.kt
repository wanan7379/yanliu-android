package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.LiveRoom

/**
 * 直播间。
 *
 * **这版用的是站方自己的播放页**，不是原生播放器 —— 原因如实说：
 * B 站直播给的是 flv/hls 直链，要先跑 `room/v1/Room/playUrl` 拿签名地址，
 * 再自己接 FLV/HLS 解码器和弹幕长连接。那是一个独立的播放器工程，
 * 不是「顺手接一下」。这版先把「点进去真的能看」这件事做出来，
 * 原生解码排在后面（和「视频流原生播放」同一个档期）。
 *
 * 桌面 UA 是必须的：移动端网页会引导去下载 App，桌面版才直接出播放器。
 */
@Composable
fun LiveRoomScreen(room: LiveRoom, onClose: () -> Unit) {
    var status by remember(room.id) { mutableStateOf("正在打开 ${room.anchor} 的直播间…") }
    val url = remember(room.id) { "https://live.bilibili.com/${room.id}" }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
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
                    // 桌面 UA：移动版会拦一层「打开 App」，桌面版直接就是播放器
                    settings.userAgentString =
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    // 有登录态的就把 B 站的 cookie 带过去：不带只能看 720p，带了才是自己的画质
                    CookieStore.cookieFor("api.bilibili.com")?.split(';')?.forEach { part ->
                        val kv = part.trim()
                        if (kv.contains('=')) cm.setCookie("https://live.bilibili.com/", kv)
                    }
                    cm.flush()
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                            YLog.i("live", "直播间打开 $u")
                        }

                        override fun onPageFinished(view: WebView, u: String?) {
                            status = ""
                            YLog.i("live", "直播间加载完成 $u")
                        }

                        override fun onReceivedError(view: WebView, code: Int, desc: String?, failingUrl: String?) {
                            status = "加载失败 $code $desc"
                            YLog.w("live", "直播间加载失败 $code $desc $failingUrl")
                        }
                    }
                    loadUrl(url)
                }
            },
        )

        Row(
            Modifier.fillMaxWidth().background(Color(0xCC101012)).statusBarsPadding().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack, "返回",
                    tint = Color.White, modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = if (status.isBlank()) "${room.anchor} · ${room.title}" else status,
                color = Color(0xFFD6D6DA), fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }
}
