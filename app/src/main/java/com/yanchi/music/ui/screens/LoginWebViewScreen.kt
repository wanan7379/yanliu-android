package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebSettings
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
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.auth.TokenStore
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/134.0.0.0 Safari/537.36"

private const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/120.0.0.0 Mobile Safari/537.36"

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
    var storageHits by remember { mutableStateOf<List<String>>(emptyList()) }
    // 页面自检：网页里到底是什么（标题、有没有密码框、有没有「登录」字样），
    // 用来区分「这是登录页」和「这是导流下载页」——WebView 内容不进 uiautomator，只能这样看
    var pageInfo by remember { mutableStateOf("页面加载中…") }
    // 白屏 / 黑屏到底是「没网」「证书错」还是「页面自己空白」，写到界面上也写进日志
    var loadError by remember { mutableStateOf<String?>(null) }
    var usingDesktop by remember(spec) { mutableStateOf(spec.desktopUa) }

    val seenHeaders = remember { ConcurrentHashMap<String, String>() }
    val seenStorage = remember { ConcurrentHashMap<String, String>() }

    fun readCookie(): String? = runCatching {
        CookieManager.getInstance().getCookie(spec.cookieHost)
    }.getOrNull()

    fun refreshHit() {
        val cookie = readCookie()
        val names = cookie?.split(';')?.map { it.trim().substringBefore('=').trim() } ?: emptyList()
        hitKeys = spec.requiredKeys.filter { it in names }
        // 存储里命中关键键名才算数（qobuz 这类 token 不放 Cookie，只放 localStorage）
        storageHits = spec.requiredKeys.filter { key ->
            seenStorage.keys.any { it.removePrefix("sess:").contains(key, ignoreCase = true) }
        }
    }

    /** 三路里任意一路真的拿到关键凭据，才算登录成功；游客也有 storage，不能算 */
    fun signedIn(): Boolean =
        hitKeys.isNotEmpty() || storageHits.isNotEmpty() || seenHeaders.isNotEmpty()

    fun probePage(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(
            "(function(){try{var t=(document.title||'').slice(0,40);" +
                "var pwd=document.querySelectorAll('input[type=password]').length;" +
                "var txt=(document.body&&document.body.innerText||'').slice(0,400);" +
                "var hasLogin=/登录|登陆|sign in|log in|scan|扫码/i.test(txt);" +
                "return t+'|'+pwd+'|'+(hasLogin?1:0)+'|'+txt.replace(/\\s+/g,' ').slice(0,60);" +
                "}catch(e){return 'ERR '+e;}})()"
        ) { raw ->
            val clean = raw?.removeSurrounding("\"")
                ?.replace("\\n", " ")?.replace("\\\"", "\"")?.replace("\\\\", "\\")
                ?: return@evaluateJavascript
            val parts = clean.split('|')
            if (parts.size >= 3) {
                val pwd = parts[1].toIntOrNull() ?: 0
                val hasLogin = parts[2] == "1"
                pageInfo = buildString {
                    append(parts[0].ifBlank { "（无标题）" })
                    if (pwd > 0) append(" · 有密码框")
                    if (hasLogin) append(" · 看到登录字样")
                    if (pwd == 0 && !hasLogin) append(" · 没看到登录入口")
                }
            }
        }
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
            probePage(webView)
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
                        if (signedIn())
                            "Cookie ${hitKeys.size} 项 · 存储 $storageCount 项 · 头 $headerCount 项"
                        else
                            "还是游客态 · 看到 $storageCount 项站点标识",
                        fontSize = 12.sp,
                        color = if (signedIn()) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "${if (usingDesktop) "桌面 UA" else "移动 UA"} · $pageInfo",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    loadError?.let {
                        Text(
                            it,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                        )
                    }
                }
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "UA",
                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.clip(CircleShape).clickable {
                            // 站点行为会变，让 UA 现场可切，切完立即重载
                            usingDesktop = !usingDesktop
                            webView?.settings?.userAgentString =
                                if (usingDesktop) DESKTOP_UA else MOBILE_UA
                            webView?.reload()
                        }.padding(8.dp),
                    )
                }
                Spacer(Modifier.size(8.dp))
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
                        // 内嵌浏览器的 UA 统一走移动端：多数站点桌面 UA 会被导到「去下载 App」的落地页，
                        // 移动 UA 才会给出真正的登录表单。
                        settings.userAgentString = if (spec.desktopUa) DESKTOP_UA else MOBILE_UA
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        // 部分登录页会混用 http 资源，混用就白屏/停摆
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.mediaPlaybackRequiresUserGesture = false
                        // 页面没绘制出来之前 WebView 是透空的，深色底会显成一块黑；
                        // 给个近黑但不透明的底，切页时不会闪黑
                        setBackgroundColor(android.graphics.Color.parseColor("#0A0A0B"))
                        webViewClient = object : WebViewClient() {
                            override fun onReceivedError(
                                view: WebView?, request: WebResourceRequest?, error: WebResourceError?,
                            ) {
                                super.onReceivedError(view, request, error)
                                val desc = error?.description?.toString() ?: "未知错误"
                                loadError = "加载失败：$desc"
                                YLog.w("login", "WebView onReceivedError ${request?.url} code=${error?.errorCode} $desc")
                            }

                            override fun onReceivedHttpError(
                                view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?,
                            ) {
                                super.onReceivedHttpError(view, request, response)
                                loadError = "HTTP ${response?.statusCode} · ${request?.url?.path}"
                                YLog.w("login", "WebView onReceivedHttpError ${response?.statusCode} ${request?.url}")
                            }

                            // 证书错默认就走取消，不 proceed：放过证书等于给中间人开门
                            override fun onReceivedSslError(
                                view: WebView?, handler: SslErrorHandler?, error: SslError?,
                            ) {
                                super.onReceivedSslError(view, handler, error)
                                loadError = "SSL 证书校验失败 · ${error?.url.orEmpty().take(60)}"
                                YLog.w("login", "WebView SSL 错误 primary=${error?.primaryError} url=${error?.url}")
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                YLog.i("login", "页面加载完成: ${url?.take(90)}")
                                refreshHit()
                                scanStorage(view)
                                probePage(view)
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
                    savedHint ?: if (signedIn())
                        "已抓到登录态，可以保存了"
                    else
                        "还没拿到 ${spec.requiredKeys.joinToString(" / ")}，先在页面里完成登录",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            YLog.i("login", "点击抓取 ${spec.sourceId}")
                            val cookie = readCookie()
                            if (!signedIn()) {
                                YLog.w("login", "${spec.sourceId} 未检出登录态，Cookie=${cookie?.length ?: 0} 存储=${seenStorage.size} 头=${seenHeaders.size}")
                                savedHint = "还没拿到登录凭据（要 ${spec.requiredKeys.joinToString(" / ")}），先完成登录"
                            } else {
                                if (!cookie.isNullOrBlank()) CookieStore.put(spec.cookieHost, cookie)
                                seenStorage.forEach { (k, v) ->
                                    TokenStore.put(spec.sourceId, "storage", k.removePrefix("sess:"), v)
                                }
                                seenHeaders.forEach { (k, v) -> TokenStore.put(spec.sourceId, "header", k, v) }
                                savedHint = "已保存：Cookie ${cookie?.length ?: 0} 字符 · 存储 ${seenStorage.size} 项 · 头 ${seenHeaders.size} 项"
                                YLog.i("login", "${spec.sourceId} 保存成功: cookie=${cookie?.length ?: 0} storage=${seenStorage.size} headers=${seenHeaders.size} host=${spec.cookieHost}")
                                onCaptured(savedHint!!)
                            }
                        }
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "抓取 Cookie / Token 并保存",
                        color = Color(0xFF1A0D00), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
