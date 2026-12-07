package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import com.yanchi.music.core.auth.TokenStore
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * 内嵌浏览器登录页，三路取凭据：
 *  1) Cookie — CookieManager.getCookie（arl / oauth_token / sessionid 这类）
 *  2) localStorage / sessionStorage — evaluateJavascript 读（token / session 这类）
 *  3) 请求头 — shouldInterceptRequest 看真实请求里的 Authorization / x-auth-token
 *
 * 只读浏览器自己发出的东西，不做模拟登录、不碰密码。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginWebViewScreen(
    spec: LoginSpec,
    onBack: () -> Unit,
    onCaptured: (String) -> Unit,
) {
    LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var hitKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    var storageCount by remember { mutableStateOf(0) }
    var headerCount by remember { mutableStateOf(0) }

    val seenHeaders = remember { ConcurrentHashMap<String, String>() }
    val seenStorage = remember { ConcurrentHashMap<String, String>() }

    fun readCookie(): String? = runCatching {
        CookieManager.getInstance().getCookie(spec.cookieHost)
    }.getOrNull()

    fun refreshHit() {
        val cookie = readCookie()
        val names = cookie?.split(';')?.map { it.trim().substringBefore('=').trim() } ?: emptyList()
        hitKeys = spec.requiredKeys.filter { it in names }
    }

    fun scanStorage(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(
            "(function(){try{var out=[];" +
                "for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);out.push(k+'='+localStorage.getItem(k));}" +
                "for(var i=0;i<sessionStorage.length;i++){var k=sessionStorage.key(i);out.push('sess:'+k+'='+sessionStorage.getItem(k));}" +
                "return out.join('\\n');}catch(e){return '';}})()"
        ) { raw ->
            val clean = raw
                ?.removePrefix("\"")?.removeSuffix("\"")
                ?.replace("\\n", "\n")?.replace("\\\"", "\"")?.replace("\\\\", "\\")
                ?: return@evaluateJavascript
            clean.split('\n').forEach { line ->
                if (line.isBlank()) return@forEach
                val idx = line.indexOf('=')
                if (idx <= 0) return@forEach
                val k = line.substring(0, idx)
                val v = line.substring(idx + 1)
                if (v.length >= 8) seenStorage[k] = v
            }
            storageCount = seenStorage.size
        }
    }

    // 页面会不断跳，登录态可能在任意时刻写进存储，所以周期性扫
    LaunchedEffect(webView, spec) {
        while (webView != null) {
            refreshHit()
            headerCount = seenHeaders.size
            scanStorage(webView)
            delay(2500)
        }
    }

    DisposableEffect(Unit) {
        onDispose { webView?.destroy() }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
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
                        if (hitKeys.isEmpty() && storageCount == 0)
                            "在下方页面完成登录"
                        else
                            "Cookie ${hitKeys.size} 项 · 存储 $storageCount 项 · 头 $headerCount 项",
                        fontSize = 12.sp,
                        color = if (hitKeys.isEmpty() && storageCount == 0) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary,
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
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                refreshHit()
                                scanStorage(view)
                            }

                            // 登录后站点会带 Bearer / x-auth-token 发请求，这里只记下头
                            override fun shouldInterceptRequest(
                                view: WebView?, request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val headers = request?.requestHeaders ?: emptyMap()
                                headers.forEach { (k, v) ->
                                    val lk = k.lowercase()
                                    if (lk == "authorization" || lk == "x-auth-token" || lk == "x-csrf-token" ||
                                        lk == "x-xsrf-token" || lk == "token" || lk == "x-access-token"
                                    ) {
                                        if (!v.isNullOrBlank()) seenHeaders[lk] = v
                                    }
                                }
                                return null
                            }
                        }
                        loadUrl(spec.loginUrl)
                        webView = this
                    }
                },
            )

            Column(
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (spec.note.isNotBlank()) {
                    Text(spec.note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    savedHint ?: if (hitKeys.isEmpty() && storageCount == 0)
                        "登录成功后点下面的按钮" else "已抓到登录态，可以保存了",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            val cookie = readCookie()
                            if (cookie.isNullOrBlank() && seenStorage.isEmpty() && seenHeaders.isEmpty()) {
                                savedHint = "还没拿到任何登录态，请先完成登录"
                            } else {
                                if (!cookie.isNullOrBlank()) CookieStore.put(spec.cookieHost, cookie)
                                seenStorage.forEach { (k, v) ->
                                    TokenStore.put(spec.sourceId, "storage", k.removePrefix("sess:"), v)
                                }
                                seenHeaders.forEach { (k, v) -> TokenStore.put(spec.sourceId, "header", k, v) }
                                savedHint = "已保存：Cookie ${cookie?.length ?: 0} 字符 · 存储 ${seenStorage.size} 项 · 头 ${seenHeaders.size} 项"
                                onCaptured(savedHint!!)
                            }
                        }
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "抓取 Cookie / Token 并保存",
                        color = Color(0xFF1A1500), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
