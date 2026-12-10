package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import android.content.Intent
import android.net.Uri
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.UaPrefs
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.auth.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
/**
 * 把主文档里的 viewport meta 删掉再交给 WebView。
 *
 * 只为一件事：`width=device-width` 会让 1200px 宽的桌面版式按手机宽排版，
 * 主容器高度算成 0，屏幕整片黑（咪咕 v5 实测：主容器 1050x0、页高=视口高）。
 * 删掉这一行，WebView 回到「默认宽视口 + 整页缩放」，也就是系统浏览器打开 PC 版的样子。
 *
 * 任何一步失败都返回 null，让 WebView 走原始请求——改写是加分项，不能变成新的故障点。
 */
private fun stripViewportMeta(url: String): WebResourceResponse? {
    val conn = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull()
    if (conn == null) {
        YLog.w("login", "改写中止：连接创建失败 $url")
        return null
    }
    return try {
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        // 这个函数只在 scaleToFit 的源上走（咪咕 PC 版 / Apple 登录页），它们默认就是桌面 UA。
        // 不能从 WebSettings 读：那是 UI 线程独占的对象。
        conn.setRequestProperty("User-Agent", DESKTOP_UA)
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
        runCatching { CookieManager.getInstance().getCookie(url) }
            .getOrNull()?.takeIf { it.isNotBlank() }
            ?.let { conn.setRequestProperty("Cookie", it) }
        val code = runCatching { conn.responseCode }.getOrElse { -1 }
        if (code != 200) {
            YLog.w("login", "改写中止：HTTP $code $url")
            return null
        }
        if (conn.contentType?.startsWith("text/html") != true) {
            YLog.w("login", "改写中止：不是 HTML（${conn.contentType}）")
            return null
        }
        val bytes = conn.inputStream.use { stream ->
            val enc = conn.contentEncoding.orEmpty().lowercase()
            if (enc.contains("gzip")) GZIPInputStream(stream).readBytes() else stream.readBytes()
        }
        val html = String(bytes, Charsets.UTF_8)
        if (!html.contains("viewport", ignoreCase = true)) {
            YLog.w("login", "改写中止：正文里没有 viewport 字样")
            return null
        }
        val stripped = html.replace(
            Regex("<meta[^>]*name=[\"']viewport[\"'][^>]*>", RegexOption.IGNORE_CASE),
            "",
        )
        YLog.i("login", "主文档已改写：删掉 viewport meta（原 ${html.length} 字符）")
        WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(stripped.toByteArray(Charsets.UTF_8)))
    } catch (t: Throwable) {
        YLog.w("login", "主文档改写失败，退回原始请求：${t.message}")
        null
    } finally {
        runCatching { conn.disconnect() }
    }
}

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
    // 保存成功后留在本页看结果，不自动退出（抓取结果要能看见）
    var savedDone by remember { mutableStateOf(false) }
    var savedDetail by remember { mutableStateOf<List<String>>(emptyList()) }
    val probeScope = rememberCoroutineScope()
    // 页面里播放时抓到的那条音视频地址：懒人的音频直链藏在请求里，页面 HTML 和 bundle 都查不到，
    // 只能在 WebView 真的播一次、把它自己发出的请求截下来
    var mediaUrl by remember { mutableStateOf<String?>(null) }
    var storageCount by remember { mutableStateOf(0) }
    var headerCount by remember { mutableStateOf(0) }
    var storageHits by remember { mutableStateOf<List<String>>(emptyList()) }
    // 页面自检：网页里到底是什么（标题、有没有密码框、有没有「登录」字样），
    // 用来区分「这是登录页」和「这是导流下载页」——WebView 内容不进 uiautomator，只能这样看
    var pageInfo by remember { mutableStateOf("页面加载中…") }
    // 上一次打过的版面指纹，避免每 2.5 秒重复刷同一条日志
    var lastProbeLine by remember { mutableStateOf("") }
    var lastLayerLine by remember { mutableStateOf("") }
    // 白屏 / 黑屏到底是「没网」「证书错」还是「页面自己空白」，写到界面上也写进日志
    var loadError by remember { mutableStateOf<String?>(null) }
    // 登录 iframe 已经被提到页面顶层时的尺寸，用来只在变化时打一行日志
    var promotedInfo by remember(spec) { mutableStateOf("") }
    // UA 记住上次用过的那个：每个源单独记，没记过才用 spec 的默认（默认桌面）。
    // 站点行为会变，桌面/移动哪个能出登录页得现场试，试完就别再让人重试一遍。
    remember(spec, context) { UaPrefs.init(context); spec.sourceId }
    var usingDesktop by remember(spec) {
        mutableStateOf(UaPrefs.isDesktop(spec.sourceId, spec.desktopUa))
    }
    // WebView 连不上站点时的兜底：直接跳系统浏览器，或手动粘贴已有 Cookie
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var retried by remember(spec) { mutableStateOf(false) }
    // 切 UA 后这一次加载要绕开磁盘缓存：同一个 URL 的缓存正文可能是旧 UA 拿到的，
    // 命中缓存等于白切。页面加载完成就恢复默认缓存策略。
    var bypassCache by remember(spec) { mutableStateOf(false) }
    // 「页面有内容但整屏全黑」已经试过软件渲染兜底了，别循环重载
    var softwareFallback by remember(spec) { mutableStateOf(false) }
    // 把内核版本显示出来：黑屏到底是内核老、还是页面自己画不出来，一眼能分
    val webViewVer = remember(context) {
        val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        Regex("Chrome/(\\d+)").find(ua)?.groupValues?.get(1)?.let { " · 内核 $it" }.orEmpty()
    }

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
        // 精确比对键名：之前用 contains 宽松匹配，结果 long/游客态下
        // app-session-id、migu-utoken-sessionid 这类含 sid 的键会被误判成「已登录」。
        storageHits = spec.requiredKeys.filter { key ->
            seenStorage.keys.any { it.removePrefix("sess:").trim() == key }
        }
    }

    /** 三路里任意一路真的拿到关键凭据，才算登录成功；游客也有 storage，不能算 */
    fun signedIn(): Boolean =
        hitKeys.isNotEmpty() || storageHits.isNotEmpty() || seenHeaders.isNotEmpty() ||
            // 还没摸到键名的源（懒人听书）：只要这一域下有 Cookie 就允许落地，不装作检测到了什么
            (spec.requiredKeys.isEmpty() && !readCookie().isNullOrBlank())

    /**
     * 站点点登录后，会把表单塞进 passport.migu.cn 的跨域 iframe。
     * 从外面既读不到它内部，也改不动它的尺寸（改了也只是在猜），之前那套撑浮层的
     * CSS/JS 注入纯属绕路。这里换个更直接的思路：把站点自己生成的那个地址
     * （带 sourceid、带回跳参数，是完整可用的）整页读过来跳过去，表单原生尺寸能输能点；
     * Cookie 仍写进同一个 CookieManager，回跳后照常抓取。
     */
    /**
     * 登录必须留在主站自己的 iframe 里跑，不能整页跳走。
     *
     * 依据是咪咕那个授权中转页（y.migu.cn/app/v3/p/api/auth/index.html）的源码：
     *   if (callbackURL === 'PostToken' && window.parent) {
     *       window.parent.postMessage({channel:'__AUTH_LOGIN__', token: ...}, '*'); return;
     *   }
     * 它只负责把 token 丢给父窗口，自己不写 Cookie、也不跳转。整页打开时
     * window.parent === window，token 丢给自己没人接，于是永远停在 loading...
     *
     * 站点那张浮层本来是正确的入口，只是 iframe 被压在 #login-content（实测 37px 高）
     * 里看不见。所以这里不改 src、不重载、不碰 UA —— 只把 iframe 挪到 body 顶层，
     * 居中摆成 420x480 并加遮罩/关闭：postMessage 的父窗口仍是主站，链路不变。
     */
    fun promoteLoginIframe(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(
            "(function(){try{" +
                "var fr=document.querySelector('.login-container #login-content iframe')" +
                "||document.querySelector('.login-container iframe');" +
                "if(!fr) return 'no-iframe';" +
                "var vw=window.innerWidth||980, vh=window.innerHeight||1400;" +
                "var W=420, H=480;" +
                "var mask=document.getElementById('yt-login-mask');" +
                "if(!mask){mask=document.createElement('div');mask.id='yt-login-mask';document.body.appendChild(mask);}" +
                "var close=document.getElementById('yt-login-close');" +
                "if(!close){close=document.createElement('div');close.id='yt-login-close';" +
                "close.textContent='×';document.body.appendChild(close);}" +
                "mask.style.cssText='position:fixed;left:0;top:0;width:'+vw+'px;height:'+vh+'px;" +
                "background:rgba(0,0,0,0.55);z-index:99990;';" +
                "close.style.cssText='position:fixed;left:'+((vw-W)/2+W-14)+'px;top:'+((vh-H)/2-18)+'px;" +
                "width:36px;height:36px;border-radius:50%;background:rgba(0,0,0,0.75);color:#fff;" +
                "font:26px/34px sans-serif;text-align:center;z-index:99992;';" +
                // 只在第一次（或在站点把它搬回去之后）才真的挪一次，避免每 2.5 秒重建
                "var atTop = fr.parentElement===document.body && fr.style.position==='fixed';" +
                "if(!atTop){" +
                "document.body.appendChild(fr);" +
                "fr.style.cssText='position:fixed;left:'+((vw-W)/2)+'px;top:'+((vh-H)/2)+'px;" +
                "width:'+W+'px;height:'+H+'px;border:0;background:#fff;z-index:99991;" +
                "border-radius:14px;box-shadow:0 10px 40px rgba(0,0,0,0.35);';}" +
                "if(!close.__yt){close.__yt=1;close.addEventListener('click',function(){" +
                "var f=document.querySelector('.login-container #login-content iframe')" +
                "||(document.body.getElementsByTagName('iframe')[0]);" +
                "if(f)f.parentNode.removeChild(f);" +
                "var m=document.getElementById('yt-login-mask');if(m)m.parentNode.removeChild(m);" +
                "close.parentNode.removeChild(close);});}" +
                "var r=fr.getBoundingClientRect();" +
                "return 'w='+Math.round(r.width)+' h='+Math.round(r.height)+' at='+Math.round(r.left)+','+Math.round(r.top);" +
                "}catch(e){return 'ERR '+e;}})()",
        ) { v ->
            val msg = v?.removeSurrounding("\"") ?: "?"
            // 每 2.5 秒探一次，尺寸没变就别刷日志
            if (msg != promotedInfo && msg != "\"no-iframe\"") {
                promotedInfo = msg
                YLog.i("login", "登录 iframe 提到顶层：$msg")
            }
        }
    }

    fun probePage(view: WebView?) {
        val target = view ?: return
        // 除了「是不是登录页」，这次把版面本身也量出来：
        // 视口尺寸、页面总高、body 底色、有没有盖满屏幕的 fixed 层。
        // 黑屏到底是「页面被压扁」「盖了一层遮罩」还是「真没画」，靠这几个数字分。
        target.evaluateJavascript(
            "(function(){try{var t=(document.title||'').slice(0,40);" +
                "var pwd=document.querySelectorAll('input[type=password]').length;" +
                "var txt=(document.body&&document.body.innerText||'').slice(0,400);" +
                "var hasLogin=/登录|登陆|sign in|log in|scan|扫码/i.test(txt);" +
                "var w=window.innerWidth,h=window.innerHeight;" +
                "var sh=document.documentElement.scrollHeight;" +
                "var sw=document.documentElement.scrollWidth;" +
                "var bg=getComputedStyle(document.body).backgroundColor;" +
                "var ov=0;document.querySelectorAll('div,section,header').forEach(function(e){" +
                "var s=getComputedStyle(e);if((s.position==='fixed'||s.position==='absolute')" +
                "&&e.offsetWidth>w*0.85&&e.offsetHeight>h*0.5)ov++;});" +
                "var sheets=document.styleSheets.length;" +
                "var rules=0;try{for(var i=0;i<sheets;i++){rules+=document.styleSheets[i].cssRules.length;}}catch(e){}" +
                "var links=document.querySelectorAll('link[rel=\"stylesheet\"]');" +
                "var dead=0;links.forEach(function(l){if(!l.sheet)dead++;});" +
                "var appKids=(document.querySelector('#app')&&document.querySelector('#app').childElementCount)||0;" +
                "var col=getComputedStyle(document.body).color;" +
                "var app=document.querySelector('#app')||document.body.firstElementChild;" +
                "var appBox=app?(app.offsetWidth+'x'+app.offsetHeight):'无';" +
                // 这里必须用数组 join 拼结果：以前是逐段 '+\'|\'+' 相接，
                // 跨 Kotlin 字符串拼接时多出一个 +，JS 里成了 sw++'|' 这种语法错，
                // 脚本每次注入都报 Uncaught SyntaxError，诊断数据一直拿不到
                "return [t,pwd,(hasLogin?1:0),w+'x'+h,sh,bg,ov," +
                "txt.replace(/\\s+/g,' ').slice(0,60),sheets,rules,col,appBox,sw," +
                "links.length,dead,appKids].join('|');" +
                "}catch(e){return 'ERR '+e;}})()"
        ) { raw ->
            val clean = raw?.removeSurrounding("\"")
                ?.replace("\\n", " ")?.replace("\\\"", "'")?.replace("\\\\", "\\")
                ?: return@evaluateJavascript
            val parts = clean.split('|')
            if (parts.size >= 7) {
                val pwd = parts[1].toIntOrNull() ?: 0
                val hasLogin = parts[2] == "1"
                val viewport = parts[3]
                val pageH = parts[4].toIntOrNull() ?: 0
                val bg = parts[5]
                val overlays = parts[6].toIntOrNull() ?: 0
                val sheets = parts.getOrNull(8)?.toIntOrNull() ?: -1
                val rules = parts.getOrNull(9)?.toIntOrNull() ?: -1
                val bodyColor = parts.getOrNull(10) ?: "?"
                val appBox = parts.getOrNull(11) ?: "?"
                val pageW = parts.getOrNull(12)?.toIntOrNull() ?: 0
                val linkCount = parts.getOrNull(13)?.toIntOrNull() ?: -1
                val deadLinks = parts.getOrNull(14)?.toIntOrNull() ?: -1
                val appKids = parts.getOrNull(15)?.toIntOrNull() ?: -1
                // 横向溢出是「PC 页面塞进窄视口」的铁证：内容宽度远超视口，眼睛看到的是左侧空白
                val overflow = pageW > 0 && pageW > (viewport.substringBefore('x').toIntOrNull() ?: 0) * 2
                val line = "版面：视口 $viewport 页宽 $pageW 页高 $pageH 底色 $bg 全屏层 $overlays " +
                        "样式表 $sheets 条/$rules 规则 字色 $bodyColor 主容器 $appBox" +
                        (if (overflow) " 【横向溢出】" else "") +
                        " 样式链接 $linkCount 条/未生效 $deadLinks 条 #app 子节点 $appKids" +
                        " 文本 ${parts[7]}"
                // 每 2.5 秒都会探一次，页面没变就别把同一条刷满日志
                if (line != lastProbeLine) {
                    lastProbeLine = line
                    YLog.i("login", line)
                }
                // 浮层里一旦挂出登录 iframe 就把它提到顶层摆正（2.5 秒一轮，很便宜）
                promoteLoginIframe(target)
                pageInfo = buildString {
                    append(parts[0].ifBlank { "（无标题）" })
                    if (pwd > 0) append(" · 有密码框")
                    if (hasLogin) append(" · 看到登录字样")
                    if (pwd == 0 && !hasLogin) append(" · 没看到登录入口")
                    append(" · $viewport 页高$pageH")
                    if (overlays > 0) append(" · $overlays 层盖屏")
                }
            }
        }
    }

    /**
     * 咪咕 auth SDK 的浮层挂出来是 0 高：`.login-container` 宽 980、高 0、只有一个子节点。
     * 容器是 absolute + 无高度参照，里面的表单全被压成 0——所以点了「登录」页面一动不动。
     * 这里给它一个铺满视口的参照系，再把内部那块撑到能放下一张登录卡。
     */
    /**
     * 直接在页面里点「登录」。
     *
     * 咪咕 v5 的登录按钮是 div.login + onClick，点了由它自己的 auth SDK 在
     * #login-content 里挂一个登录浮层（we.config withCookie:true）。
     * 但整页按 PC 版排版后会被缩放塞进手机宽，那个按钮在屏幕上只剩二十来像素，
     * 手指基本踩不准——所以这里不走触摸，直接调它的 click()。
     */
    fun tapPageLogin(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(
            "(function(){try{" +
                "var info='';" +
                "var probe=[document.querySelector('.right-login .login')," +
                "document.querySelector('div.login'),document.querySelector('.login')];" +
                "for(var q=0;q<probe.length;q++){var e0=probe[q];" +
                "info+=q+':'+(e0?('y '+Math.round(e0.getBoundingClientRect().width)+'x'+Math.round(e0.getBoundingClientRect().height)):'n')+' ';}" +
                "var loginNodes=0;[].forEach.call(document.querySelectorAll('*'),function(e){" +
                "if(e.children.length===0&&(e.textContent||'').trim().length<=4&&/登录|登陆/.test(e.textContent))loginNodes++;});" +
                "var head=(document.body.innerText||'').replace(/\\s+/g,' ').slice(0,180);" +
                "var more='dom['+info+'] loginNodes='+loginNodes+' box='+Math.round(window.innerWidth)+'x'+Math.round(window.innerHeight)+' txt='+head;" +
                "for(var i=0;i<probe.length;i++){if(probe[i]){probe[i].click();return 'clicked .login || '+more;}}" +
                "var els=[].slice.call(document.querySelectorAll('a,button,div,span'));" +
                "for(var j=0;j<els.length;j++){var e=els[j];var t=(e.textContent||'').trim();" +
                "if((t==='登录'||t==='立即登录'||t==='登陆')&&e.offsetHeight>0){e.click();return 'clicked '+t;}}" +
                "return '没找到登录按钮 || '+more;}catch(e){return 'ERR '+e;}})()",
        ) { r ->
            val msg = r?.removeSurrounding("\"")
            YLog.i("login", "页面内登录：${msg ?: "?"}")
            runCatching {
                java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "overlay.txt")
                    .appendText("点击: " + (msg ?: "?") + "\n")
            }
            // 点完等一下：站点挂出登录 iframe 就整页跳过去，不再复盘高度
            target.postDelayed({
                target.evaluateJavascript(
                    "(function(){var c=document.querySelector('.login-container');" +
                        "if(!c) return '没有浮层';" +
                        "var f=c.querySelector('iframe');" +
                        "return '浮层已出现 h='+c.offsetHeight+' iframe='+(f?(f.getAttribute('src')||'').slice(0,80):'none');" +
                        "})()",
                ) { rr -> YLog.i("login", "登录浮层自检：${rr?.removeSurrounding("\"") ?: "?"}") }
                promoteLoginIframe(target)
            }, 1200)
        }
    }

    /**
     * 内容在 DOM 里、样式表也生效，但页面高度是 0、屏幕全黑——这时候唯一有用的信息
     * 是「屏幕中央那个像素到底属于谁」。elementFromPoint 会把命中的元素连同它的
     * opacity / visibility / 背景色一起交出来：#app 里的容器被某个 0 高 flex 撑不住，
     * 还是被一层透明遮罩盖住，这个答案分得干净。
     */
    fun probeLayers(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(
            "(function(){try{if(!document.body||!document.documentElement)return 'not-ready';" +
                "var pts=[[180,60],[180,277],[180,450],[40,277],[320,277]];" +
                "var out=[];pts.forEach(function(p){var e=document.elementFromPoint(p[0],p[1]);" +
                "if(!e){out.push('null');return;}var s=getComputedStyle(e);" +
                "out.push((e.tagName||'')+'#'+(e.id||'-')+' op='+s.opacity+' vis='+s.visibility" +
                "+' bg='+s.backgroundColor+' z='+s.zIndex+' h='+Math.round(e.getBoundingClientRect().height));});" +
                "var app=document.querySelector('#app');var k='';" +
                "if(app){var n=Math.min(app.children.length,4);for(var i=0;i<n;i++){" +
                "var c=app.children[i];var s2=getComputedStyle(c);var r=c.getBoundingClientRect();" +
                "k+=c.tagName+' h='+Math.round(r.height)+' w='+Math.round(r.width)+' op='+s2.opacity" +
                "+' dis='+s2.display+' pos='+s2.position+' ov='+s2.overflow+' | ';}}" +
                "var htmlS=getComputedStyle(document.documentElement);" +
                "var bodyS=getComputedStyle(document.body);" +
                "return 'html[hov='+htmlS.overflow+' hh='+htmlS.height+'] body[ov='+bodyS.overflow" +
                "+' h='+bodyS.height+'] pts['+out.join(' ;; ')+'] kids['+k+']';" +
                "}catch(e){return 'ERR '+e;}})()",
        ) { raw ->
            val clean = raw?.removeSurrounding("\"")
                ?.replace("\\n", " ")?.replace("\\\"", "'")?.replace("\\\\", "\\")
                ?: return@evaluateJavascript
            if (clean.isNotBlank() && clean != lastLayerLine) {
                lastLayerLine = clean
                YLog.i("login", "元素层：$clean")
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

    // 页面有内容、也有高度，但画面整片黑：先把当前画面缩到 36×72 采样亮度，
    // 真的全黑就切软件渲染层再重载一次。系统浏览器能开、内嵌全黑，多半卡在这里。
    fun checkBlackScreen(view: WebView?) {
        val target = view ?: return
        if (softwareFallback) return
        // 已经走软件渲染层就没必要再查了
        if (target.layerType == View.LAYER_TYPE_SOFTWARE) return
        target.postDelayed({
            if (softwareFallback) return@postDelayed
            target.evaluateJavascript(
                "(document.body&&document.body.innerText||'').length"
            ) { raw ->
                val len = raw?.trim()?.removeSurrounding("\"")?.toIntOrNull() ?: 0
                if (len < 30) return@evaluateJavascript
                val w = 36
                val h = 72
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(android.graphics.Color.BLACK)
                val drawn = runCatching { target.draw(canvas) }.isSuccess
                var sum = 0L
                if (drawn) {
                    for (y in 0 until h) for (x in 0 until w) {
                        val p = bmp.getPixel(x, y)
                        sum += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3
                    }
                }
                bmp.recycle()
                val avg = if (drawn) sum / (w * h) else -1
                YLog.i("login", "渲染自检：文本 $len 字，平均亮度 $avg")
                if (drawn && avg in 0..8) {
                    softwareFallback = true
                    YLog.w("login", "页面有内容但整屏画不出来，切软件渲染重载一次")
                    target.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    target.reload()
                }
            }
        }, 900)
    }

    // 页面会不断跳，登录态可能在任意时刻写进存储，所以周期性扫
    LaunchedEffect(webView, spec) {
        while (webView != null) {
            refreshHit()
            headerCount = seenHeaders.size
            scanStorage(webView)
            probePage(webView)
            probeLayers(webView)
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
                        "${if (usingDesktop) "桌面 UA" else "移动 UA"} · $pageInfo$webViewVer",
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
                            // 切完立刻重载：UA 只对新发出的请求生效，reload 有可能命中缓存还带着旧 UA，
                            // 所以直接重新 load 一次登录页，确保这次的请求头里就是新 UA。
                            usingDesktop = !usingDesktop
                            UaPrefs.put(
                                spec.sourceId,
                                if (usingDesktop) UaPrefs.DESKTOP else UaPrefs.MOBILE,
                            )
                            webView?.settings?.userAgentString =
                                if (usingDesktop) DESKTOP_UA else MOBILE_UA
                            loadError = null
                            retried = false
                            // 这次请求不许走磁盘缓存，否则可能拿回旧 UA 缓存的页面
                            bypassCache = true
                            webView?.settings?.cacheMode = WebSettings.LOAD_NO_CACHE
                            webView?.loadUrl(spec.loginUrl)
                            YLog.i(
                                "login",
                                "${spec.sourceId} 切到 ${if (usingDesktop) "桌面" else "移动"} UA 并重载 ${spec.loginUrl}",
                            )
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
                        // 内嵌浏览器默认桌面 UA：移动 UA 在多数站点会被导到「去下载 App」的落地页
                        // （实测 pan.quark.cn 移动 UA 直接 302 到 h5.sm.cn），只有桌面 UA 才给真正的登录页。
                        // 站点行为会变，界面上的 UA 键可现场切回移动。
                        settings.userAgentString = if (usingDesktop) DESKTOP_UA else MOBILE_UA
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        // 页面自带 viewport meta 就尊重它。
                        // scaleToFit：桌面版式（咪咕 PC 版、Apple 登录页）按整页缩放塞进屏幕，
                        // 并放开双指放大，否则表单框被挤扁、输入框溢出容器。
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = spec.scaleToFit
                        settings.setSupportZoom(spec.scaleToFit)
                        settings.builtInZoomControls = spec.scaleToFit
                        settings.displayZoomControls = false
                        settings.textZoom = 100
                        // 部分登录页会混用 http 资源，混用就白屏/停摆
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.mediaPlaybackRequiresUserGesture = false
                        // 白底，不是深色底。
                        // 实测咪咕 v5：body 底色 transparent、字色 rgb(0,0,0)，
                        // 之前给近黑底(#0A0A0B)等于「黑字刷在黑纸上」——内容早就在画，
                        // 只是被自己的衬底吃掉了，看起来就是整屏全黑。
                        // 登录页绝大多数是浅色主题，白底最安全；深色主题的站(Apple)自带底色，不受影响。
                        setBackgroundColor(android.graphics.Color.WHITE)
                        // 关键：Compose 的 AndroidView 里 WebView 走 GPU 合成，在部分 ROM 上
                        // 会出现「DOM 有几百字、view.draw() 采出来也有像素（亮度 10），屏幕上却整片黑」，
                        // 也就是最后一步贴屏丢了。实测咪咕 v5 在系统浏览器正常、内嵌全黑，正是这一例。
                        // 登录页不需要 60fps 动画，走软件渲染最稳；页面真的卡再单独回退。
                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                        // 页面自己报的错只有这里能看到：SPA 挂载失败、脚本被 CSP 拦、
                        // 样式表被 MIME 拒绝，都会在这条通道里冒出来。
                        // 注意：compileSdk 37 的 WebViewClient 里没有 onConsoleMessage（实测 javap 无此方法），
                        // 只有 WebChromeClient 上还留着这个回调。
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                                val level = m.messageLevel() ?: return true
                                if (level >= ConsoleMessage.MessageLevel.WARNING) {
                                    YLog.w(
                                        "login",
                                        "console[$level] ${m.message().take(200)} " +
                                            "@${m.sourceId()?.takeLast(40)}:${m.lineNumber()}",
                                    )
                                }
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {

                            override fun onReceivedError(
                                view: WebView?, request: WebResourceRequest?, error: WebResourceError?,
                            ) {
                                super.onReceivedError(view, request, error)
                                if (request?.isForMainFrame == false) return
                                val desc = error?.description?.toString() ?: "未知错误"
                                // 区分「网络层拒绝连接」和「页面自己白」：CONNECTION_REFUSED 说明解析到了地址
                                // 但对方端口直接拒连，多半是这个网络把它拦了，不是登录页本身的问题
                                loadError = when {
                                    desc.contains("ERR_CONNECTION_REFUSED") ->
                                        "网络拒绝连接（ERR_CONNECTION_REFUSED）：这个网络连不上 ${Uri.parse(spec.loginUrl).host}，" +
                                            "换 WiFi/流量再试，或点下面用系统浏览器打开；已有 Cookie 可直接粘贴保存"
                                    desc.contains("ERR_NAME_NOT_RESOLVED") ->
                                        "域名解析失败：DNS 被拦或网络异常，换网络重试"
                                    desc.contains("ERR_TIMED_OUT") ->
                                        "连接超时：网络到不了站点，换网络重试"
                                    desc.contains("ERR_SSL") ->
                                        "证书/HTTPS 握手失败：网络中间人拦截，换网络重试"
                                    else -> "加载失败：$desc"
                                }
                                YLog.w("login", "WebView onReceivedError ${request?.url} code=${error?.errorCode} $desc")
                                // 偶发的瞬时失败，自动重载一次；再失败就交给上面那两个手动入口
                                if (!retried) {
                                    retried = true
                                    view?.postDelayed({ view.reload() }, 1200)
                                }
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
                        // 主文档已经在 shouldInterceptRequest 里把 viewport meta 删掉了，
                        // 这里只对没走改写的站点兜一次，且绝不 reload——
                        // reload 会重新解析 HTML，meta 又回来，反而把视口变回 360。
                        // 主站重新加载（含登录后回跳）就把跳转标记复位，
                        // 下次再挂 iframe 还能跳
                        val isMiguMain = url?.contains("music.migu.cn") == true
                        // 在站内页面接一次 postMessage，把 __AUTH_LOGIN__ 的 token 打进日志：
                        // 有这行就说明登录链路真的跑通了（站点 SDK 同时也是靠它完成登录的）
                        if (isMiguMain) {
                            view?.evaluateJavascript(
                                "(function(){if(window.__ytMsgListener)return 'on';window.__ytMsgListener=1;" +
                                    "window.addEventListener('message',function(e){try{" +
                                    "var d=e.data;var s=(typeof d==='string')?d:JSON.stringify(d);" +
                                    "console.log('[yt-auth] from='+(e.origin||'-')+' '+String(s).slice(0,220));}catch(x){}});" +
                                    "return 'on';})()",
                            ) { _ -> }
                        }
                        // PC 版补高只对主站生效：passport 是它自己的移动页，
                        // 强设 html/body/#app 高度只会把人家布局搞塌
                        if (spec.scaleToFit && isMiguMain) {
                            view?.evaluateJavascript(
                                "(function(){try{" +
                                    "var ns=document.querySelectorAll('meta[name=\"viewport\"]');" +
                                    "for(var i=0;i<ns.length;i++){ns[i].parentNode.removeChild(ns[i]);}" +
                                    // 实测咪咕 PC 版：html/body/#app 的 height 全是 0，
                                    // 内部再用 height:100% 和 flex:1 —— 它们认父元素的 height，
                                    // 不认 min-height，所以链条一直断在 0，白底上什么都看不到。
                                    // 这里直接给 height(不是 min-height)，把链条接上。
                                    // 一律用实测像素：这套 WebView 里 vh 不可靠（删掉 viewport meta 后
                                    // 基准会退化成个位数像素），calc(100vh-96px) 算出来就是 0，
                                    // 整页内容被塌成 0 高 —— 连带登录按钮和浮层一起消失。
                                    "var H=(window.innerHeight||600);" +
                                    "document.documentElement.style.height=H+'px';" +
                                    "document.body.style.height=H+'px';" +
                                    "var a=document.querySelector('#app');" +
                                    "var fixed=0;" +
                                    "if(a){a.style.height=H+'px';" +
                                    "for(var k=0;k<a.children.length;k++){" +
                                    "var c=a.children[k];" +
                                    "if(c.offsetHeight<50){c.style.minHeight=(H-96)+'px';fixed++;}}}" +
                                    "return 'html='+document.documentElement.offsetHeight" +
                                    "+' body='+document.body.offsetHeight" +
                                    "+' app='+(a?a.offsetHeight:-1)+' 补高='+fixed;" +
                                    "}catch(e){return 'ERR '+e;}})()",
                            ) { r ->
                                val msg = r?.removeSurrounding("\"")
                                YLog.i("login", "根节点高度处理：${msg ?: "?"}")
                            }
                        }
                        super.onPageFinished(view, url)
                                YLog.i("login", "页面加载完成: ${url?.take(90)}")
                                // 切 UA 的那一次绕过了缓存，这里恢复默认，别让后续请求每次都重新拉
                                if (bypassCache) {
                                    bypassCache = false
                                    view?.settings?.cacheMode = WebSettings.LOAD_DEFAULT
                                    // UA 切换也把软件层兜底重置，让新页面按正常路径先试一次
                                    softwareFallback = false
                                }
                                refreshHit()
                                scanStorage(view)
                                probePage(view)
                                checkBlackScreen(view)
                            }

                            // 登录后站点会带 Bearer / x-auth-token 发请求，这里只记下头
                            override fun shouldInterceptRequest(
                                view: WebView?, request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                // 桌面版式的站点（咪咕 PC 版 / Apple 登录页）自带
                                // <meta name=viewport content="width=device-width">，
                                // 这一行会让 WebView 把 1200px 的 PC 版式按 360 排版：
                                // 主容器宽度还勉强算出 1050，高度直接塌成 0，整屏因此全黑。
                                // 在 onPageFinished 里摘 meta 来晚了（布局已按 360 算完），
                                // reload 又会把 meta 带回来，所以只能在响应源头删这一行。
                                // 注意：这个回调跑在 WebView 的 IO 线程，WebSettings 不是线程安全的。
                                // 0.13.8 里在这里读 view.settings.userAgentString，异常被 runCatching
                                // 静默吞掉——既是"改写从未触发"的真因，也让 0.13.9 撤掉兜底后直接闪退。
                                // 现在一律用常量 UA，且整段自己兜住异常，绝不让它冲进 WebView 内部。
                                // 只对主站删 viewport：passport 登录页靠自己的 viewport 排版，
                                // 删了它就按 980 宽重排、整页缩成一团
                                val isMiguMainReq = request?.url?.toString()?.contains("music.migu.cn") == true
                                if (spec.scaleToFit && request != null && request.isForMainFrame && isMiguMainReq) {
                                    YLog.i(
                                        "login",
                                        "命中主文档请求 ${request.method} ${request.url}，尝试删 viewport meta",
                                    )
                                    val rewritten = try {
                                        stripViewportMeta(request.url.toString())
                                    } catch (t: Throwable) {
                                        YLog.w("login", "改写抛出异常，按原始请求继续：${t.javaClass.simpleName} ${t.message}")
                                        null
                                    }
                                    if (rewritten != null) return rewritten
                                }
                                // 截音频请求：懒人这类「播放地址由页面运行时拼出来」的站，只有这里能看见真链
                                val reqUrl = request?.url?.toString()
                                if (!reqUrl.isNullOrBlank() && spec.sourceId == "lrts" &&
                                    (reqUrl.contains(".m4a") || reqUrl.contains(".mp3") ||
                                        reqUrl.contains("audio.lrts") || reqUrl.contains("audiostream"))
                                ) {
                                    YLog.i("login", "lrts 音频请求: ${reqUrl.take(300)}")
                                    view?.post { if (mediaUrl != reqUrl) mediaUrl = reqUrl }
                                }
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
                if (loadError != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "用系统浏览器打开",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(spec.loginUrl))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                        YLog.i("login", "跳系统浏览器: ${spec.loginUrl}")
                                    }.onFailure { YLog.w("login", "跳浏览器失败: ${it.message}") }
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                        Text(
                            "粘贴 Cookie 保存",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { pasteText = readCookie().orEmpty(); showPaste = true }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
                if (spec.note.isNotBlank()) {
                    Text(spec.note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 桌面版式页面被缩放后，「登录」按钮在屏幕上只剩二十来像素，手指踩不准。
                // 这个入口直接调它自己的 click()，不依赖触摸坐标。
                if (spec.scaleToFit) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                YLog.i("login", "手动触发页面内登录按钮")
                                tapPageLogin(webView)
                            }
                            .padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "页面内点登录（页面里点不出登录框就用这个）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                if (savedDone && (savedDetail.isNotEmpty() || mediaUrl != null)) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            "抓取结果",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        savedDetail.forEach { line ->
                            Text(
                                line,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        mediaUrl?.let { url ->
                            Text(
                                "截到的音频地址：$url",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Text(
                    savedHint ?: if (spec.requiredKeys.isEmpty())
                        "这个源还没定关键键名，登录完直接点保存，Cookie 会全量落地"
                    else if (signedIn())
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
                            if (savedDone) {
                                onCaptured(savedHint ?: "已保存")
                                return@clickable
                            }
                            YLog.i("login", "点击抓取 ${spec.sourceId}")
                            val cookie = readCookie()
                            if (!signedIn()) {
                                YLog.w("login", "${spec.sourceId} 未检出登录态，Cookie=${cookie?.length ?: 0} 存储=${seenStorage.size} 头=${seenHeaders.size}")
                                savedHint = if (spec.requiredKeys.isEmpty())
                                    "这一域下还没 Cookie，先把登录页走完"
                                else
                                    "还没拿到登录凭据（要 ${spec.requiredKeys.joinToString(" / ")}），先完成登录"
                            } else {
                                if (!cookie.isNullOrBlank()) CookieStore.put(spec.cookieHost, cookie)
                                seenStorage.forEach { (k, v) ->
                                    TokenStore.put(spec.sourceId, "storage", k.removePrefix("sess:"), v)
                                }
                                seenHeaders.forEach { (k, v) -> TokenStore.put(spec.sourceId, "header", k, v) }
                                savedHint = "已保存：Cookie ${cookie?.length ?: 0} 字符 · 存储 ${seenStorage.size} 项 · 头 ${seenHeaders.size} 项"
                                // 只打键名不打值：要确认关键凭据到底落在 Cookie 还是 localStorage、
                                // 叫什么名，后面的解析器才接得准（上一版只听「contains sid」会假命中）
                                val cookieKeys = cookie?.split(';')?.map { it.trim().substringBefore('=').trim() }
                                    ?.filter { it.isNotEmpty() }?.take(20) ?: emptyList()
                                val storageKeys = seenStorage.keys.map { it.removePrefix("sess:") }.take(30)
                                YLog.i("login", "${spec.sourceId} 保存成功: cookie=${cookie?.length ?: 0} storage=${seenStorage.size} headers=${seenHeaders.size} host=${spec.cookieHost}")
                                YLog.i("login", "${spec.sourceId} cookieKeys=${cookieKeys.joinToString(",")}")
                                YLog.i("login", "${spec.sourceId} storageKeys=${storageKeys.joinToString(",")}")
                                YLog.i("login", "${spec.sourceId} 命中 required=${spec.requiredKeys.joinToString("/")} -> cookieHits=${hitKeys.joinToString(",")} storageHits=${storageHits.joinToString(",")}")
                                savedDone = true
                                if (spec.sourceId == "lrts") {
                                    // 两件事一次问清楚：①服务器认不认这个登录态（getUserInfo 有昵称就是认）
                                    // ②搜索到底通不通（参数名是 keyWord，不是 keyword）
                                    probeScope.launch {
                                        val who = withContext(Dispatchers.IO) { probeLrtsWho(cookie) }
                                        val search = withContext(Dispatchers.IO) { probeLrtsSearch(cookie) }
                                        savedDetail = savedDetail + listOf(who, search)
                                        YLog.i("login", "lrts who: $who")
                                        YLog.i("login", "lrts search: $search")
                                    }
                                }
                                savedDetail = buildList {
                                    add("Cookie：${cookie?.length ?: 0} 字符，${cookieKeys.size} 个键")
                                    if (cookieKeys.isNotEmpty()) add(cookieKeys.joinToString("、"))
                                    add("存储：${seenStorage.size} 项")
                                    if (storageKeys.isNotEmpty()) add(storageKeys.take(12).joinToString("、"))
                                    add("响应头：${seenHeaders.size} 项")
                                    add(
                                        "命中关键键：" + when {
                                            hitKeys.isNotEmpty() -> "Cookie → ${hitKeys.joinToString("、")}"
                                            storageHits.isNotEmpty() -> "存储 → ${storageHits.joinToString("、")}"
                                            seenHeaders.isNotEmpty() -> "响应头 → ${seenHeaders.keys.joinToString("、")}"
                                            else -> "无"
                                        },
                                    )
                                }
                            }
                        }
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        if (savedDone) "已保存 · 返回音源中心" else "抓取 Cookie / Token 并保存",
                        color = Color(0xFF1A0D00), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (showPaste) {
            AlertDialog(
                onDismissRequest = { showPaste = false },
                title = { Text("粘贴 ${spec.displayName} 的 Cookie") },
                text = {
                    Column {
                        Text(
                            "把浏览器里复制到的整段 Cookie 贴进来（形如 a=1; b=2; c=3），" +
                                "会按 ${spec.cookieHost} 归到「${spec.displayName}」的登录态。",
                            fontSize = 12.sp,
                        )
                        OutlinedTextField(
                            value = pasteText,
                            onValueChange = { pasteText = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 4,
                            maxLines = 8,
                            placeholder = { Text("a=1; b=2; …", fontSize = 12.sp) },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val c = pasteText.trim()
                        if (c.isBlank()) {
                            savedHint = "粘贴内容是空的"
                        } else {
                            CookieStore.put(spec.cookieHost, c)
                            savedHint = "已手写保存 Cookie ${c.length} 字符"
                            YLog.i("login", "手动粘贴 Cookie 保存 ${spec.sourceId}: ${c.length} 字符")
                            onCaptured(savedHint!!)
                            showPaste = false
                        }
                    }) { Text("保存") }
                },
                dismissButton = {
                    TextButton(onClick = { showPaste = false }) { Text("取消") }
                },
            )
        }
    }
}

/**
 * 只给懒人听书用的探针。
 *
 * 为什么放在 App 里：这条搜索接口未登录一律 485、站点又没有公开的结构文档，
 * 与其照猜，不如让真机把原始响应摆出来 —— 参数名 keyWord（大写 W）就是这么试出来的。
 */
private fun probeLrtsGet(pathWithQuery: String, cookie: String?): String {
    if (cookie.isNullOrBlank()) return "没有 Cookie，探针没法打"
    val conn = runCatching {
        (URL("https://m.lrts.me/" + pathWithQuery).openConnection() as HttpURLConnection)
    }.getOrNull() ?: return "探针建连失败"
    return runCatching {
        conn.requestMethod = "GET"
        conn.connectTimeout = 12000
        conn.readTimeout = 15000
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36",
        )
        conn.setRequestProperty("Cookie", cookie)
        conn.setRequestProperty("Referer", "https://m.lrts.me/")
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrElse { "探针异常: ${it.message}" }.also { conn.disconnect() }
}

/** 服务器认不认这份登录态：返回昵称 + 打码手机号就说明认 */
private fun probeLrtsWho(cookie: String?): String {
    val raw = probeLrtsGet("ajax/getUserInfo", cookie)
    return runCatching {
        val o = org.json.JSONObject(raw)
        val nick = o.optString("nickname")
        if (nick.isBlank()) {
            "账号探针：未登录（${o.optString("msg")}）"
        } else {
            "账号探针：已登录 · " + nick + " · " + o.optString("phone")
        }
    }.getOrElse { ("账号探针：" + raw).take(160) }
}

/** 搜索探针：参数名是 keyWord；把总数 + 前三本书拎出来，不丢一坨 JSON 给人看 */
private fun probeLrtsSearch(cookie: String?): String {
    val raw = probeLrtsGet(
        "ajax/search?keyWord=" + java.net.URLEncoder.encode("鬼吹灯", "UTF-8"),
        cookie,
    )
    return runCatching {
        val o = org.json.JSONObject(raw)
        val data = o.optJSONObject("data")
            ?: return@runCatching ("搜索探针：data=null（apiStatus=" + o.optInt("apiStatus") + "）")
        val books = data.optJSONObject("bookResult")
        val list = books?.optJSONArray("list")
        val sb = StringBuilder("搜索探针(keyWord=鬼吹灯)：共 ")
        sb.append(books?.optInt("count")).append(" 本")
        val n = minOf(3, list?.length() ?: 0)
        if (n > 0) sb.append("；前三本：")
        for (i in 0 until n) {
            val it = list!!.getJSONObject(i)
            if (i > 0) sb.append(" / ")
            sb.append(it.optString("name")).append("（").append(it.optString("author"))
                .append("，").append(it.optInt("sections")).append("集）")
        }
        sb.toString()
    }.getOrElse { ("搜索探针：" + raw).take(220) }
}
