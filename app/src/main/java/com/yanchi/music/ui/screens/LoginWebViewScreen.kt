package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.LoginSpec
import kotlinx.coroutines.delay

/**
 * 内嵌浏览器登录页：打开源的官方登录页，用户自己登录，
 * 我们只从 CookieManager 读对应域名的 Cookie，不做任何模拟登录。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginWebViewScreen(
    spec: LoginSpec,
    onBack: () -> Unit,
    onCaptured: (String) -> Unit,
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var hitKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedHint by remember { mutableStateOf<String?>(null) }

    fun readCookie(): String? = runCatching {
        CookieManager.getInstance().getCookie(spec.cookieHost)
    }.getOrNull()

    fun refreshHit() {
        val cookie = readCookie()
        if (cookie.isNullOrBlank()) {
            hitKeys = emptyList()
            return
        }
        val names = cookie.split(';').map { it.trim().substringBefore('=').trim() }
        hitKeys = spec.requiredKeys.filter { it in names }
    }

    // 页面加载后持续看 Cookie 有没有出现关键项，出现就提示可以抓取了
    LaunchedEffect(webView, spec) {
        while (webView != null) {
            refreshHit()
            delay(1500)
        }
    }

    DisposableEffect(Unit) {
        onDispose { webView?.destroy() }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            // 顶栏
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.ArrowBack, null,
                        modifier = Modifier.size(22.dp).clip(CircleShape).clickable { onBack() },
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${spec.displayName} 登录",
                        fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        if (hitKeys.isEmpty()) "在下方页面完成登录" else "已检测到登录态：" + hitKeys.joinToString(" · "),
                        fontSize = 12.sp,
                        color = if (hitKeys.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    )
                }
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Refresh, null,
                        modifier = Modifier.size(20.dp).clip(CircleShape).clickable { webView?.reload() },
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.loadsImagesAutomatically = true
                        settings.userAgentString = settings.userAgentString
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                refreshHit()
                            }
                        }
                        loadUrl(spec.loginUrl)
                        webView = this
                    }
                },
            )

            // 底部说明 + 抓取
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (spec.note.isNotBlank()) {
                    Text(
                        spec.note, fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    savedHint ?: if (hitKeys.isEmpty()) "登录成功后点右侧「抓取 Cookie」" else "关键 Cookie 已就位，可以抓取了",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            val cookie = readCookie()
                            if (cookie.isNullOrBlank()) {
                                savedHint = "还没拿到 Cookie，请先完成登录"
                            } else {
                                CookieStore.put(spec.cookieHost, cookie)
                                savedHint = "已保存 ${cookie.length} 字符的登录态"
                                onCaptured(cookie)
                            }
                        }
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "抓取 Cookie 并保存",
                        color = Color(0xFF1A1500), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
