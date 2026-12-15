package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.ui.theme.Palette

/**
 * 抖音验证窗：用一个真正显示在屏幕上的 WebView 打开抖音首页，让用户自己把 NoCaptcha 滑过去。
 * 过了之后点右上角，把这一轮的 cookie 整串存回 CookieStore —— 隐藏 WebView 后面就带这份去请求。
 *
 * 前提是不伪装桌面 UA（跟设备自洽），并打开第三方 cookie —— 验证码组件在别的域，吃不到 cookie 就过不去。
 */
@Composable
fun DouyinVerifyScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf("正在打开抖音 · 滑过验证后点右上角「存 Cookie」") }
    var stored by remember { mutableStateOf(-1) }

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
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    CookieStore.cookieFor("www.douyin.com")?.split(';')?.forEach { part ->
                        val kv = part.trim()
                        if (kv.contains('=')) cm.setCookie("https://www.douyin.com/", kv)
                    }
                    cm.flush()
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                            YLog.i("verify", "打开 $url")
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            val n = runCatching {
                                CookieManager.getInstance().getCookie("https://www.douyin.com/")?.length ?: 0
                            }.getOrDefault(0)
                            status = "页面已加载 · cookie $n 字符 · 滑过验证后点右上角"
                            YLog.i("verify", "完成 $url cookie=$n")
                        }

                        override fun onReceivedError(view: WebView, code: Int, desc: String?, failingUrl: String?) {
                            status = "加载失败 $code $desc"
                            YLog.w("verify", "加载失败 $code $desc $failingUrl")
                        }
                    }
                    loadUrl("https://www.douyin.com/?recommend=1")
                }
            },
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color(0xCC101012))
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "抖音验证",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (stored > 0) "已存 $stored 字符，可以返回了" else status,
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                )
            }
            TextButton(onClick = {
                CookieManager.getInstance().flush()
                val raw = runCatching {
                    CookieManager.getInstance().getCookie("https://www.douyin.com/")
                }.getOrNull().orEmpty()
                if (raw.isBlank()) {
                    Toast.makeText(context, "还没读到 cookie，再等页面一会", Toast.LENGTH_SHORT).show()
                } else {
                    CookieStore.put("www.douyin.com", raw)
                    stored = raw.length
                    YLog.i("verify", "存回 cookie ${raw.length} 字符")
                    Toast.makeText(context, "已存 ${raw.length} 字符", Toast.LENGTH_SHORT).show()
                }
            }) {
                Text("存 Cookie", color = Palette.Amber, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }

        Text(
            "验证码滑不过去就多刷两次；一直过不去说明这台设备的 WebView 指纹已被风控盯上。",
            color = Color.White.copy(alpha = 0.5f),
            fontSize = 10.sp,
            lineHeight = 14.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}
