package com.yanchi.music.ui.screens

import com.yanchi.music.core.coroutines.io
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
import java.net.URL
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fingerprint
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
import com.yanchi.music.core.auth.FpPrefs
import com.yanchi.music.core.bridge.DesktopFingerprint
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.LrtsProbe
import com.yanchi.music.core.auth.UaPrefs
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.auth.TokenStore
import com.yanchi.music.ui.screens.login.LoginPageJs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 内嵌浏览器登录页，三路取凭据：Cookie（CookieManager）、
 * localStorage/sessionStorage（evaluateJavascript）、请求头（shouldInterceptRequest）。
 *
 * 只读浏览器自己发出的东西，不做模拟登录、不碰密码。
 */

@Composable
fun LoginWebViewScreen(
    spec: LoginSpec,
    onBack: () -> Unit,
    onCaptured: (String) -> Unit,
) {
    val context = LocalContext.current

    // 键盘弹起不许改窗口大小：adjustResize 会缩视口，登录页按小视口重排，二维码被挤到角落。
    // ADJUST_NOTHING 让键盘盖在页面上，视口不动。
    DisposableEffect(Unit) {
        val w = context.findLoginActivity()?.window
        val old = w?.attributes?.softInputMode
        w?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onDispose {
            if (w != null && old != null) w.setSoftInputMode(old)
        }
    }

    // 网页控制台噪音条数。用 int 数组当可变格子：一秒能进几十条，
    // 走 mutableStateOf 会把重组打成一片。
    val consoleNoise = remember { intArrayOf(0) }

    // 噪音只汇总不丢弃：离开页面时补一条总数
    DisposableEffect(Unit) {
        onDispose {
            if (consoleNoise[0] > 0) {
                YLog.i("login", "网页控制台噪音压掉 ${consoleNoise[0]} 条（chrome-extension 探测等，与登录无关）")
            }
        }
    }

    // 抖音进登录页前那一趟「清身份键」是否还没干（用数组承载：factory 与回调跨重组共享）
    val cleanPending = remember { booleanArrayOf(false) }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var hitKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    // 保存后留在本页，抓取结果要能看见
    var savedDone by remember { mutableStateOf(false) }
    var savedDetail by remember { mutableStateOf<List<String>>(emptyList()) }
    val probeScope = rememberCoroutineScope()
    // 页面播放时抓到的音视频直链：藏在请求里，HTML/bundle 都查不到，
    // 只能让 WebView 真播一次、截它自己发出的请求
    var mediaUrl by remember { mutableStateOf<String?>(null) }
    var storageCount by remember { mutableStateOf(0) }
    var headerCount by remember { mutableStateOf(0) }
    var storageHits by remember { mutableStateOf<List<String>>(emptyList()) }
    // 页面自检：标题、有无密码框、有无「登录」字样，用来区分登录页和导流下载页
    var pageInfo by remember { mutableStateOf("页面加载中…") }
    // 上一次打过的版面/元素层指纹，避免每 2.5 秒刷同一条日志
    var lastProbeLine by remember { mutableStateOf("") }
    var lastLayerLine by remember { mutableStateOf("") }
    // 白屏/黑屏的原因：没网、证书错、还是页面自己空白
    var loadError by remember { mutableStateOf<String?>(null) }
    // iframe 提到顶层后的尺寸，只在变化时打日志
    var promotedInfo by remember(spec) { mutableStateOf("") }
    // UA 按源记住上次用过的：站点行为会变，桌面/移动哪个能出登录页得现场试一次就别再重试
    remember(spec, context) { UaPrefs.init(context); spec.sourceId }
    var usingDesktop by remember(spec) {
        mutableStateOf(UaPrefs.isDesktop(spec.sourceId, spec.desktopUa))
    }
    // 只有抖音需要指纹对齐：桌面 UA 跑桌面站，而 WebView 的 navigator.platform 是
    // 「Linux aarch64」，两套身份叠在一条请求里。别的站本就自洽，别去动。
    // 开关默认关：关 = 真实设备身份，开 = 伪造桌面身份（见 [FpPrefs]）。
    val isDouyinLogin = remember(spec) { spec.loginUrl.contains("douyin.com") }

    // 抖音登录期间让常驻签名页退场：它和这一页共用同一个 douyin.com 存储
    // （localStorage 按 origin 共享、cookie 罐是进程级单例），两边同时开着就是两条身份
    // 往同一份 s_v_web_id / msToken 上写，登录页等于带着别人的设备身份去登。
    // 退场用销毁而不是冻结：`pauseTimers()` 是进程级的，会把这一页一起冻住。
    DisposableEffect(Unit) {
        if (isDouyinLogin) com.yanchi.music.data.source.douyin.DyWarm.hold("login")
        onDispose {
            if (isDouyinLogin) com.yanchi.music.data.source.douyin.DyWarm.release("login")
        }
    }
    remember(spec, context) { FpPrefs.init(context) }
    var fpAligned by remember(spec) { mutableStateOf(FpPrefs.isAligned(spec.sourceId)) }
    // 抖音「真登录了吗」：不看 Cookie（游客也有一整套），只看页面自己——右上角还有没有「登录」按钮。
    // dyState 是原始自述串，写进日志与界面；dyLogged 才是判定结果。
    var dyLogged by remember(spec) { mutableStateOf(false) }
    var dyState by remember(spec) { mutableStateOf("") }
    var lastDyLine by remember(spec) { mutableStateOf("") }
    // 服务端返回的昵称：登上去就显示，比"已保存"三个字可信
    var dyNick by remember(spec) { mutableStateOf("") }
    // Cookie 罐（CookieManager）侧的键快照：页面里的 document.cookie 看不见 HttpOnly 的
    // sessionid，只有这里能确认「服务端新发的会话到底进没进罐」
    var lastJarLine by remember(spec) { mutableStateOf("") }
    var lastJarKeys by remember(spec) { mutableStateOf<Set<String>>(emptySet()) }
    // sessionid 归一的目标值：同一个值只写一次，避免每轮都 setCookie + flush
    var lastNormSid by remember(spec) { mutableStateOf("") }
    // 已收起过的 sessionid、上次打印的段原貌（都在防抖，别每 2.5 秒刷一遍罐和日志）
    var pinnedSid by remember(spec) { mutableStateOf("") }
    var lastSidParts by remember(spec) { mutableStateOf("") }
    // WebView 连不上站点时的兜底：直接跳系统浏览器，或手动粘贴已有 Cookie
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var retried by remember(spec) { mutableStateOf(false) }
    // 切 UA 后这次加载要绕开磁盘缓存：同一 URL 的缓存正文可能是旧 UA 拿到的。
    // 页面加载完成即恢复默认缓存策略。
    var bypassCache by remember(spec) { mutableStateOf(false) }
    // 「有内容但整屏全黑」已试过软件渲染兜底，别循环重载
    var softwareFallback by remember(spec) { mutableStateOf(false) }
    // 内核版本上屏：黑屏是内核老还是页面画不出来，一眼能分
    val webViewVer = remember(context) {
        val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        Regex("Chrome/(\\d+)").find(ua)?.groupValues?.get(1)?.let { " · 内核 $it" }.orEmpty()
    }

    val seenHeaders = remember { ConcurrentHashMap<String, String>() }
    val seenStorage = remember { ConcurrentHashMap<String, String>() }
    // 写穿专用：页面每次写 cookie 都把「这一条」推过来。桥看不见 HttpOnly 会话 Cookie，
    // 只作补充，落库时与 CookieManager 的完整串合并
    val liveCookie = remember { ConcurrentHashMap<String, String>() }
    // 已落库过的键，避免每次 setItem 都重写一遍 SharedPreferences
    val flushedKeys = remember { java.util.Collections.synchronizedSet(HashSet<String>()) }

    fun readCookie(): String? = runCatching {
        CookieManager.getInstance().getCookie(spec.cookieHost)
    }.getOrNull()

    /**
     * 从一串 cookie 里取 sessionid 的值。
     *
     * 只认 **32 位十六进制**：同名多份并存时 `CookieManager.getCookie` 会把它们挤成一段，
     * 长度能到 91 位（06:04 / 06:08 两份真机日志都是 `sessionid=有 fb62f3…91位`）。
     * 以前只判 `length > 20`，把拼接串当成了真值，还拿它做过归一和落库。
     */
    fun sessionId(raw: String): String = raw.split(';')
        .map { it.trim() }
        .filter { it.startsWith("sessionid=") }
        .map { it.substringAfter('=').trim() }
        .firstOrNull { com.yanchi.music.core.auth.WebCookieBridge.isSid(it) }
        .orEmpty()

    /** 罐里 sessionid 那几段的原貌（长度 + 首尾），用来定位「拼接串」到底拼了什么 */
    fun sidParts(raw: String): String = raw.split(';')
        .map { it.trim() }
        .filter {
            it.startsWith("sessionid=") || it.startsWith("sid_tt=") || it.startsWith("sid_guard=")
        }
        .joinToString(" | ") { seg ->
            val name = seg.substringBefore('=').trim()
            val v = seg.substringAfter('=', "").trim()
            if (v.length > 16) "$name=${v.take(8)}…${v.takeLast(6)}(${v.length})" else "$name=$v(${v.length})"
        }

    /**
     * 把罐里的 sessionid 收敛成唯一一条：按「常见 path × 两套域」删干净，再写目标那条。
     *
     * 不用 [com.yanchi.music.core.auth.WebCookieBridge.expire] 了事：那个只删 `Path=/`，
     * 而 Android 删 cookie 只作用于完全相同的 (domain, path) —— 站点在 `/jingxuan`、`/follow`
     * 上留过副本就删不掉，`getCookie` 继续拼出 91 位那种串。
     */
    fun pinSession(sid: String, why: String) {
        if (!com.yanchi.music.core.auth.WebCookieBridge.isSid(sid)) return
        if (sid == pinnedSid) return
        pinnedSid = sid
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val ban = listOf("sessionid", "sessionid_ss", "sid_tt")
        var hit = 0
        for (u in listOf("https://www.douyin.com/", "https://douyin.com/")) {
            for (path in SID_PATHS) {
                for (name in ban) {
                    if (runCatching { cm.setCookie(u, "$name=; Max-Age=0; Path=$path") }.isSuccess) hit++
                    if (runCatching { cm.setCookie(u, "$name=; Max-Age=0; Path=$path; Domain=.douyin.com") }.isSuccess) hit++
                }
            }
        }
        val stamp = "Max-Age=15552000; Path=/; Secure"
        for (u in listOf("https://www.douyin.com/", "https://douyin.com/")) {
            cm.setCookie(u, "sessionid=$sid; $stamp; Domain=.douyin.com")
            cm.setCookie(u, "sessionid_ss=$sid; $stamp; Domain=.douyin.com")
            cm.setCookie(u, "sid_tt=$sid; $stamp; Domain=.douyin.com")
            cm.setCookie(u, "sessionid=$sid; $stamp")
        }
        cm.flush()
        YLog.i(
            "login",
            "sessionid 收成一条（$why）：目标 ${sid.take(6)}…32位，删 $hit 次，读回 ${sidParts(readCookie().orEmpty())}",
        )
    }

    /**
     * 罐里同名 sessionid 有两份时，把 `getCookie` 看到的那份校准到 `sid_guard` 上的那份。
     *
     * 依据：`sid_guard` 的格式是 `sessionid|过期秒|签发秒|日期`，前缀就是这份会话真正的 sessionid，
     * 而 `sid_guard` 只有一条。真机日志（05:43）里 `sid_guard=427fb8…`（05:42:59 验证码登录签发），
     * 而 `getCookie` 读出来的是 `fb62f3…`（登录前就在罐里的游客那份）—— 两条同名并存，
     * 服务端取到游客那条，于是 `profile/self` 一直回 8。这里不等站点自己修，直接把
     * `sessionid` / `sessionid_ss` / `sid_tt` 覆盖成 `sid_guard` 那份（带 domain 的也写一遍）。
     */
    fun normalizeSession() {
        val jar = readCookie().orEmpty()
        val sid = sessionId(jar)
        // 锚点用「库里落库的那份」，不用 sid_guard：游客也有一份 sid_guard，前缀就是它自己的
        // sessionid —— 06:04:08 那次实际打出的是 `fb62f3… → fb62f3…`，等于把游客值又写了一遍。
        val anchor = sessionId(com.yanchi.music.core.auth.CookieStore.cookieFor(spec.cookieHost).orEmpty())
        if (anchor.isBlank() || anchor == sid) return
        pinSession(anchor, "罐里 ${sid.ifBlank { "空" }} 与库里 ${anchor.take(6)}… 不一致")
    }

    fun refreshHit() {
        val cookie = readCookie()
        val names = cookie?.split(';')?.map { it.trim().substringBefore('=').trim() } ?: emptyList()
        hitKeys = spec.requiredKeys.filter { it in names }
        // 存储里命中关键键名才算数（qobuz 这类 token 只放 localStorage）。
        // 必须精确比对键名：contains 会把 app-session-id、migu-utoken-sessionid 这类含 sid 的键误判成已登录。
        storageHits = spec.requiredKeys.filter { key ->
            seenStorage.keys.any { it.removePrefix("sess:").trim() == key }
        }
    }

    /**
     * 写穿落库：页面写什么立刻存什么，不等点「保存」、也不等 2.5 秒一轮的扫描。
     *
     * 站点把 `sessionid` 写进 cookie 那一瞬没人接，用户不点保存界面上就一直是「未登录」。
     */
    fun persistLive() {
        if (savedDone) return
        // 清身份那一趟页面还在 robots.txt 上，这时候读到的 cookie 是没清完的状态，
        // 落库只会把上一轮那套存回库里。
        if (cleanPending[0]) return
        // 抖音：页面还是游客态就别落库。游客会话和真会话长得一模一样（都有 sessionid /
        // sid_guard / login_time，6 小时有效期），落进去只会让「已保存」这句话继续骗人，
        // 还会把上一份真会话顶掉。等页面自己认了（登录按钮消失）再存。
        if (isDouyinLogin && !dyLogged) {
            // 页面自述游客态，但罐里可能已经换了一份**新签发的** sessionid（服务端发了、页面还没认）。
            // 以前这种一律不落库，于是库里永远是旧那份；而旧那份正是以前建页时被
            // injectCookies 灌回罐里的东西 —— 服务端取到旧的判游客、判游客又不落库，闭环。
            // 现在只要值和库里那份不同就落：变了的只可能是站点新签发。
            val live = sessionId(readCookie().orEmpty())
            val old = sessionId(com.yanchi.music.core.auth.CookieStore.cookieFor(spec.cookieHost).orEmpty())
            if (live.isBlank() || live == old) {
                if (savedHint == null) savedHint = "页面还是游客态（右上角仍有登录按钮）· 暂不落库"
                return
            }
            YLog.i(
                "login",
                "抖音 sessionid 已换新（库里 ${old.take(6)}…${old.length} 位 → 罐里 ${live.take(6)}…${live.length} 位），先落库再等页面认",
            )
        }
        val full = readCookie().orEmpty()
        if (full.isBlank() && liveCookie.isEmpty()) return
        val merged = run {
            val map = LinkedHashMap<String, String>()
            fun eat(raw: String) {
                raw.split(';').forEach { part ->
                    val t = part.trim()
                    if (t.isEmpty() || !t.contains('=')) return@forEach
                    map[t.substringBefore('=').trim()] = t.substringAfter('=', "").trim()
                }
            }
            eat(full)
            liveCookie.forEach { (k, v) -> if (k.isNotBlank() && v.isNotEmpty()) map[k] = v }
            map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
        val changed = merged.isNotBlank() && merged != CookieStore.cookieFor(spec.cookieHost)
        if (changed) {
            CookieStore.put(spec.cookieHost, merged)
            // 新登录态进来，上次「已过期」的结论作废，否则内容源页还挂旧红字
            com.yanchi.music.core.auth.AuthProbe.invalidate(spec.sourceId)
        }
        // 存储与请求头也当场落库：这两个不经过 CookieManager，只能靠桥
        seenStorage.forEach { (k, v) ->
            val key = "s:${spec.sourceId}:$k"
            if (flushedKeys.add(key)) TokenStore.put(spec.sourceId, "storage", k.removePrefix("sess:"), v)
        }
        seenHeaders.forEach { (k, v) ->
            val key = "h:${spec.sourceId}:$k"
            if (flushedKeys.add(key)) TokenStore.put(spec.sourceId, "header", k, v)
        }
        if (changed || savedHint == null) {
            savedHint = "已自动落库 · Cookie ${merged.length} 字符 · 存储 ${seenStorage.size} 项 · 头 ${seenHeaders.size} 项"
            YLog.i("login", "${spec.sourceId} 写穿落库: cookie=${merged.length} storage=${seenStorage.size} headers=${seenHeaders.size}")
        }
        refreshHit()
    }

    /** 三路里任意一路真的拿到关键凭据，才算登录成功；游客也有 storage，不能算 */
    fun signedIn(): Boolean =
        // 抖音单列：它的 requiredKeys 对游客恒真（游客也有 sessionid），只能信页面
        if (isDouyinLogin) dyLogged
        else
        hitKeys.isNotEmpty() || storageHits.isNotEmpty() || seenHeaders.isNotEmpty() ||
            // 还没摸到键名的源（懒人听书）：只要这一域下有 Cookie 就允许落地，不装作检测到了什么
            (spec.requiredKeys.isEmpty() && !readCookie().isNullOrBlank())

    /**
     * 登录必须留在主站自己的 iframe 里跑，不能整页跳走。
     *
     * 站点授权中转页只把 token postMessage 给 window.parent，自己不写 Cookie 也不跳转；
     * 整页打开时 window.parent === window，token 丢给自己没人接，永远停在 loading。
     * iframe 被压在 #login-content 里（实测 37px 高）看不见，所以这里不改 src、不重载、
     * 不碰 UA，只把 iframe 挪到 body 顶层居中摆成 420x480；postMessage 父窗口仍是主站。
     */
    fun promoteLoginIframe(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(LoginPageJs.PROMOTE_IFRAME) { v ->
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
        // 顺带量版面：视口尺寸、页面总高、body 底色、有无盖满屏幕的 fixed 层，
        // 黑屏是「被压扁」「盖了遮罩」还是「真没画」，靠这几个数字分。
        target.evaluateJavascript(LoginPageJs.PROBE_PAGE) { raw ->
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
                // 每 2.5 秒都会探一次，页面没变就别刷满日志
                if (line != lastProbeLine) {
                    lastProbeLine = line
                    YLog.i("login", line)
                }
                // 浮层挂出登录 iframe 就提到顶层；只有 spec.promoteIframe 的源有这种被压扁的跨域 iframe
                if (spec.promoteIframe) promoteLoginIframe(target)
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
     * 直接在页面里点「登录」。
     *
     * 登录按钮是 div.login + onClick，由站点自己的 auth SDK 在 #login-content 挂浮层。
     * 整页按 PC 版排版后按钮只剩二十来像素，手指踩不准，所以这里不走触摸，直接调 click()。
     */
    fun tapPageLogin(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(LoginPageJs.TAP_LOGIN) { r ->
            val msg = r?.removeSurrounding("\"")
            YLog.i("login", "页面内登录：${msg ?: "?"}")
            runCatching {
                java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "overlay.txt")
                    .appendText("点击: " + (msg ?: "?") + "\n")
            }
            // 点完等一下再自检浮层高度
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
     * 全黑但 DOM 有内容时，唯一有用的信息是「屏幕中央那个像素属于谁」。
     * elementFromPoint 带回命中的元素及其 opacity/visibility/背景色，能分清
     * 「容器被 0 高 flex 撑不住」还是「被一层透明遮罩盖住」。
     */
    fun probeLayers(view: WebView?) {
        val target = view ?: return
        target.evaluateJavascript(LoginPageJs.PROBE_LAYERS) { raw ->
            val clean = raw?.removeSurrounding("\"")
                ?.replace("\\n", " ")?.replace("\\\"", "'")?.replace("\\\\", "\\")
                ?: return@evaluateJavascript
            if (clean.isNotBlank() && clean != lastLayerLine) {
                lastLayerLine = clean
                YLog.i("login", "元素层：$clean")
            }
        }
    }

    /**
     * 抖音到底登上没有——问页面，不问 Cookie。
     *
     * 判定只看「右上角还有没有登录按钮」：游客态那个红按钮一定在，登进去它就消失。
     * 顺带把头像、登录面板、二维码图片的状态一起记下来（`qr=512x512` 是真出码了，
     * `qr=no-img`/`broken` 才是没码），这样下一次不用再靠截图猜二维码有没有渲染。
     * 状态一变就翻 dyLogged，并把此前攒下的写穿数据补落一次库——登录落地那一瞬
     * 页面只会写 cookie、不会替我们触发保存。
     */
    fun probeDouyin(view: WebView?, label: String) {
        val target = view ?: return
        target.evaluateJavascript(LoginPageJs.DY_STATE) { raw ->
            val s = raw?.removeSurrounding("\"")?.replace("\\\"", "\"") ?: return@evaluateJavascript
            if (s.startsWith("ERR") || s.isBlank()) return@evaluateJavascript
            dyState = s
            val btn = Regex("btn=(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val bodyLen = Regex("body=(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            // 同源身份接口的结论：p=profile/self 的 status_code，w=webcast/user/me 的 status_code
            val p = Regex("p=(-?\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val w = Regex("w=(-?\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val nick = Regex("nick=([^|]*)").find(s)?.groupValues?.get(1).orEmpty()
            val meKnown = p >= 0 || w >= 0
            val meLogged = p == 0 || w == 0
            // 页面还没画出来时按钮也是 0，那种情况不算登录，别抢跑
            val uiLogged = btn == 0 && bodyLen > 200
            // 服务端说登录了才算；接口还没回话时退一步信页面（否则用户永远存不上）
            val logged = meLogged || (!meKnown && uiLogged)
            val note = when {
                meLogged -> "服务端认了这份会话"
                meKnown -> "服务端说未登录(p=$p w=$w)"
                else -> "身份接口还没回话，先看页面"
            }
            dyNick = runCatching { java.net.URLDecoder.decode(nick, "UTF-8") }.getOrDefault("")
            val line = "$label：$s → ${if (logged) "已登录" else "仍是游客态"}（$note）"
            if (line != lastDyLine) {
                lastDyLine = line
                YLog.i("login", "抖音登录态 $line")
            }
            if (logged && !dyLogged) {
                dyLogged = true
                YLog.i("login", "抖音登录落地：$note，补落一次登录态")
                persistLive()
            } else if (!logged && dyLogged) {
                dyLogged = false
                YLog.w("login", "抖音登录态掉了：$note")
            }
        }
    }

    /** 首页不点「登录」不出码，替用户点一下；点完等码出来再自检 */
    fun openDouyinPanel(view: WebView?, delayProbeMs: Long = 3000) {
        val target = view ?: return
        target.evaluateJavascript(LoginPageJs.DY_OPEN) { raw ->
            val msg = raw?.removeSurrounding("\"")
            YLog.i("login", "抖音登录面板：${msg ?: "?"}")
            if (msg == null || !msg.startsWith("clicked")) return@evaluateJavascript
            target.postDelayed({ probeDouyin(target, "出码后") }, delayProbeMs)
        }
    }

    /**
     * Cookie 罐体检：页面 `document.cookie` 看不到 HttpOnly 的 `sessionid`，
     * 只有 `CookieManager.getCookie()` 能看见。真机日志里出现过这个组合——
     * 服务端「登录设备」记着 04:27:37 验证码登录成功，页面里 Cookie 也从 14849 涨到 16688，
     * 可同源身份接口仍回 p=8，紧接着一次刷新后 Cookie 又缩回游客的那一套。
     * 到底是「新会话没进罐」还是「进了罐又被服务端否掉」，只能靠罐侧的键名变化来分。
     */
    fun probeJar(label: String) {
        val jar = readCookie().orEmpty()
        val keys = jar.split(';').map { it.trim().substringBefore('=').trim() }
            .filter { it.isNotEmpty() }.toSet()
        val sid = sessionId(jar)
        val sidTag = if (sid.isBlank()) "无" else "有 ${sid.take(6)}…${sid.length}位"
        val line = "$label：罐 ${jar.length} 字符 ${keys.size} 键 sessionid=$sidTag"
        // 罐里 sessionid 那几段的原貌，一变就打一条：91 位那个拼接串拼了什么，只能这么看
        val parts = sidParts(readCookie().orEmpty())
        if (parts != lastSidParts) {
            lastSidParts = parts
            YLog.i("login", "sessionid 段原貌：$parts")
        }
        // 登录页对罐只读：不再做 sessionid 归一/收条。0.18.25 能登进去就是因为它什么都不写，
        // 站点自己一条会话原地替换；我们代它挑选哪条该留，反而把它挑成了游客那条。
        if (line != lastJarLine) {
            lastJarLine = line
            val added = keys - lastJarKeys
            val gone = lastJarKeys - keys
            YLog.i(
                "login",
                "抖音 Cookie 罐 $line" +
                    (if (added.isEmpty()) "" else " 新增=${added.take(8).joinToString(",")}") +
                    (if (gone.isEmpty()) "" else " 消失=${gone.take(8).joinToString(",")}"),
            )
            lastJarKeys = keys
        }
    }

    fun scanStorage(view: WebView?) {
        val target = view ?: return
        val before = seenStorage.size
        target.evaluateJavascript(LoginPageJs.SCAN_STORAGE) { raw ->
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
            // 跨域 iframe 里的写入和 HttpOnly Cookie 桥看不到，只能靠这里对账
            if (seenStorage.size != before && !savedDone) persistLive()
        }
    }

    // 页面有内容也有高度但整片黑：采样亮度（36×72 全黑判定 0..8），
    // 真全黑就切软件渲染层重载一次
    fun checkBlackScreen(view: WebView?) {
        val target = view ?: return
        if (softwareFallback) return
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

    // 登录态可能在任意时刻写进存储，cookie/存储/请求头已是写穿的（LoginWriteThrough），
    // 这里只做对账：页面自检 2.5 秒一拍，存储全量扫 15 秒一次。
    LaunchedEffect(webView, spec) {
        var tick = 0
        while (webView != null) {
            refreshHit()
            headerCount = seenHeaders.size
            if (tick % 6 == 0) scanStorage(webView)
            if (isDouyinLogin) {
                probeDouyin(webView, "轮询")
                probeJar("轮询")
            }
            probePage(webView)
            probeLayers(webView)
            tick++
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
                        "${if (usingDesktop) "桌面 UA" else "移动 UA"}" +
                            (if (isDouyinLogin) " · 真实设备指纹" else "") +
                            " · $pageInfo$webViewVer",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (isDouyinLogin && dyState.isNotBlank()) {
                        // 页面自述：有没有登录按钮、二维码是几乘几。出问题看这一行就够了
                        val qr = Regex("qr=([^|]+)").find(dyState)?.groupValues?.get(1) ?: "?"
                        Text(
                            (if (dyLogged) "已登入" + (if (dyNick.isBlank()) "" else " · $dyNick")
                            else "服务端说未登录") + " · 码 $qr",
                            fontSize = 11.sp,
                            color = if (dyLogged) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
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
                            // 切完立刻重载：UA 只对新请求生效，reload 可能命中旧缓存，
                            // 直接 load 一次确保请求头里就是新 UA。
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
                // 指纹对齐开关：抖音不再出示。0.18.25 能登进去的配置是「桌面 UA + 真实设备指纹」，
                // 伪造出来的 Windows 指纹与真机 Linux aarch64 自相矛盾，用它只会多一个可疑项。
                // 其他站点仍可切；图标用矢量 Icons.Rounded.Fingerprint。
                if (!isDouyinLogin) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(
                            if (fpAligned) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Fingerprint, "指纹对齐",
                            modifier = Modifier.size(26.dp).clip(CircleShape).clickable {
                                fpAligned = !fpAligned
                                FpPrefs.put(spec.sourceId, fpAligned)
                                loadError = null
                                retried = false
                                bypassCache = true
                                webView?.settings?.cacheMode = WebSettings.LOAD_NO_CACHE
                                webView?.loadUrl(spec.loginUrl)
                                YLog.i(
                                    "login",
                                    "${spec.sourceId} 指纹对齐 -> " +
                                        (if (fpAligned) "开：navigator 改写成 Windows 桌面"
                                        else "关：保留真实设备指纹") + "，重载 ${spec.loginUrl}",
                                )
                            }.padding(7.dp),
                            tint = if (fpAligned) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.size(8.dp))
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

            // 视口高度取这一页真正的可用高度（屏幕高减标题栏、说明区、底部按钮），
            // 进页面量一次就钉死，不能用整屏像素，否则页面比可视区大、二维码被推出框外。
            androidx.compose.foundation.layout.BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
            ) {
            val webHeight = remember { maxHeight }
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(webHeight),
                factory = { ctx ->
                    WebView(ctx).apply {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        // 默认桌面 UA：移动 UA 在多数站点会被导到「去下载 App」的落地页
                        // （实测 pan.quark.cn 移动 UA 直接 302 到 h5.sm.cn）。界面上的 UA 键可现场切回移动。
                        settings.userAgentString = if (usingDesktop) DESKTOP_UA else MOBILE_UA
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        // 页面自带 viewport meta 就尊重它。
                        // scaleToFit：初始按整页缩放塞进屏幕（只有桌面版式站点开，否则表单被挤扁、输入框溢出）。
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = spec.scaleToFit
                        // 双指缩放对全部登录页放开：桌面 UA 下页面按 980px 排版硬塞进手机屏，
                        // 字小到点不中验证码框，得让用户现场捏合放大。纯手势，不写存储、不改 UA、不碰 cookie。
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.textZoom = 100
                        // 部分登录页会混用 http 资源，混用就白屏/停摆
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.mediaPlaybackRequiresUserGesture = false
                        // 白底不是深色底：实测咪咕 v5 body 底色 transparent、字色 rgb(0,0,0)，
                        // 近黑底等于「黑字刷在黑纸上」，看起来就是整屏全黑。
                        // 登录页绝大多数是浅色主题，白底最安全；深色主题站自带底色，不受影响。
                        setBackgroundColor(android.graphics.Color.WHITE)
                        // Compose 的 AndroidView 里 WebView 走 GPU 合成，部分 ROM 上会
                        // 「DOM 有内容、draw() 也有像素，屏幕却整片黑」（贴屏那一步丢了）。
                        // 登录页不需要 60fps 动画，走软件渲染最稳；页面真的卡再单独回退。
                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                        // 页面自己报的错只有这里能看到：SPA 挂载失败、脚本被 CSP 拦、
                        // 样式表被 MIME 拒绝。compileSdk 37 的 WebViewClient 没有 onConsoleMessage，
                        // 只有 WebChromeClient 上还有这个回调。
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                                val level = m.messageLevel() ?: return true
                                if (level < ConsoleMessage.MessageLevel.WARNING) return true
                                val msg = m.message()
                                // 登录页一打开就刷几百条 "Fetch API cannot load chrome-extension://…"
                                // （页面自己在探浏览器扩展），整条丢弃只计数，离开页面时汇总一条。
                                if (isConsoleNoise(msg)) {
                                    consoleNoise[0]++
                                    return true
                                }
                                YLog.w(
                                    "login",
                                    "console[$level] ${msg.take(200)} " +
                                        "@${m.sourceId()?.takeLast(40)}:${m.lineNumber()}",
                                )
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
                                // 区分「网络层拒绝连接」和「页面自己白」：CONNECTION_REFUSED 说明
                                // 解析到了地址但端口拒连，多半是网络拦的，不是登录页的问题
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
                                // 只对「根本连不上」重试。ERR_CONNECTION_ABORTED / ERR_FAILED 不一样：
                                // 那是请求被主动掐断——站点登录成功后自己换页、或前一次导航被新导航接管，
                                // 都会报这两个；以前一律 reload，等于把刚接上的登录后续硬拆一次，
                                // 页面于是又回游客态。
                                val cancelled = desc.contains("ERR_CONNECTION_ABORTED") ||
                                    desc.contains("ERR_FAILED") ||
                                    desc.contains("ERR_ABORTED")
                                if (cancelled) {
                                    YLog.i("login", "主框架请求被取消（站点自己换页/抢占），不重载")
                                } else if (!retried) {
                                    retried = true
                                    view?.postDelayed({ view.reload() }, 1200)
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?,
                            ) {
                                super.onReceivedHttpError(view, request, response)
                                // 子资源 4xx/5xx（抖音首页每屏都有几条失败请求）不该算「页面加载失败」，
                                // 以前不筛主框架，界面上就会挂一条误导性的红字
                                if (request?.isForMainFrame != true) return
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

                            // 抖音：页面自报 navigator.platform 是「Linux aarch64」、screen 是 361×801，
                            // 而 UA 是 Windows Chrome，同一条请求两套身份，发评论被 403。
                            // 页面一开就对齐（只对抖音）。
                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                // 抖音不伪造指纹：0.18.25 能登进去的配置就是
                                // 桌面 UA + 真实设备指纹（Linux aarch64）。伪造的 Windows
                                // 指纹与真机自相矛盾（自检里长期 `env=矛盾`），只会多一个可疑项。
                                if (!isDouyinLogin && fpAligned) DesktopFingerprint.inject(view, "login")
                                // 写穿钩子尽量早挂：站点脚本一跑起来就会写 cookie，挂晚了只能等对账
                                view?.evaluateJavascript(LoginPageJs.WRITE_THROUGH) { r ->
                                    if (r != null && !r.contains("on")) {
                                        YLog.w("login", "写穿钩子未挂上：$r")
                                    }
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                // 每页加载完再挂一次：SPA 重写脚本会让钩子丢
                                view?.evaluateJavascript(LoginPageJs.WRITE_THROUGH) { _ -> }
                                // 抖音在解析完再补一次：onPageStarted 那次可能被导航丢掉，
                                // 而签名 SDK 是发请求那一刻才读 navigator。只有开着指纹对齐才补。
                                if (isDouyinLogin) {
                                    // 抖音保持真实设备身份，只记一行环境自检便于对照
                                    DesktopFingerprint.probe(view, "login", "抖音页已就绪（不伪装指纹）")
                                }
                                // 抖音：等页面把首屏画稳再问一次「登没登」，没登就替用户点开登录面板出码。
                                if (isDouyinLogin) {
                                    // 同源身份探针要在页面里常驻轮询：登录成功那一刻页面 UI 不会刷新，
                                    // 只有这个 fetch 能在同一个 WebView 里问出服务端到底认不认
                                    view?.evaluateJavascript(LoginPageJs.DY_ME_WATCH) { r ->
                                        val m = r?.removeSurrounding("\"")
                                        if (m != "on") YLog.w("login", "抖音身份探针未挂上：$m")
                                    }
                                    view?.postDelayed({
                                        probeDouyin(view, "首屏")
                                        openDouyinPanel(view)
                                    }, 2600)
                                }
                                // 主文档的 viewport meta 已在 shouldInterceptRequest 里删掉，
                                // 这里只兜没走改写的站点，且绝不 reload——reload 会让 meta 回来、视口变回 360。
                                // 主站重新加载（含登录后回跳）就把跳转标记复位，下次再挂 iframe 还能跳
                        val isMiguMain = url?.contains("music.migu.cn") == true
                        // 站内页面接一次 postMessage，把 __AUTH_LOGIN__ 的 token 打进日志：
                        // 有这行就说明登录链路真的跑通了
                        if (isMiguMain) {
                            view?.evaluateJavascript(
                                "(function(){if(window.__ytMsgListener)return 'on';window.__ytMsgListener=1;" +
                                    "window.addEventListener('message',function(e){try{" +
                                    "var d=e.data;var s=(typeof d==='string')?d:JSON.stringify(d);" +
                                    "console.log('[yt-auth] from='+(e.origin||'-')+' '+String(s).slice(0,220));}catch(x){}});" +
                                    "return 'on';})()",
                            ) { _ -> }
                        }
                        // PC 版补高只对主站生效：passport 是它自己的移动页，强设高度会把布局搞塌
                        if (spec.scaleToFit && isMiguMain) {
                            view?.evaluateJavascript(
                                "(function(){try{" +
                                    "var ns=document.querySelectorAll('meta[name=\"viewport\"]');" +
                                    "for(var i=0;i<ns.length;i++){ns[i].parentNode.removeChild(ns[i]);}" +
                                    // 实测咪咕 PC 版 html/body/#app 的 height 都是 0，内部用 height:100%
                                    // 和 flex:1 认父元素 height、不认 min-height，链条断在 0 → 白底全空。
                                    // 直接给 height（不是 min-height）接上链条。
                                    // 一律用实测像素：这套 WebView 里 vh 不可靠（删掉 viewport meta 后
                                    // 基准退化成个位数像素，calc(100vh-96px) 算出来是 0，整页塌成 0 高）。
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
                                // 桌面版式的站点自带 <meta name=viewport content="width=device-width">，
                                // 这一行让 WebView 把 1200px 的 PC 版式按 360 排版，主容器高度塌成 0 整屏全黑。
                                // onPageFinished 里摘 meta 太晚（布局已按 360 算完），reload 又会带回来，
                                // 只能在响应源头删这一行。
                                // 约束：本回调跑在 WebView 的 IO 线程，WebSettings 不是线程安全的，
                                // 一律用常量 UA，绝不读 view.settings，且整段自己兜异常。
                                // 只对主站删 viewport：passport 登录页靠自己的 viewport 排版，
                                // 删了会按 980 宽重排、整页缩成一团
                                val vpHost = spec.rewriteViewportHost
                                val hitVpHost = vpHost != null && request?.url?.toString()?.contains(vpHost) == true
                                if (spec.scaleToFit && request != null && request.isForMainFrame && hitVpHost) {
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
                                // 截音频请求：播放地址由页面运行时拼出来，只有这里能看见真链
                                val reqUrl = request?.url?.toString()
                                if (!reqUrl.isNullOrBlank() && spec.mediaUrlPatterns.isNotEmpty() &&
                                    spec.mediaUrlPatterns.any { reqUrl.contains(it) }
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
                        // 写穿：页面每次写 cookie / 存储 / 请求头都当场接住
                        addJavascriptInterface(
                            LoginWriteThrough(
                                onCookie = { raw ->
                                    val kv = raw.substringBefore(';').trim()
                                    if (kv.contains('=')) {
                                        liveCookie[kv.substringBefore('=').trim()] =
                                            kv.substringAfter('=', "").trim()
                                    }
                                    post { persistLive() }
                                },
                                onStorage = { key, value ->
                                    if (key.isNotBlank() && value.length >= 8) seenStorage[key] = value
                                    post { persistLive() }
                                },
                                onStorageGone = { key ->
                                    seenStorage.remove(key)
                                    post { persistLive() }
                                },
                                onHeader = { name, value ->
                                    val lk = name.lowercase()
                                    if (lk == "authorization" || lk == "x-auth-token" ||
                                        lk == "x-csrf-token" || lk == "x-xsrf-token" ||
                                        lk == "token" || lk == "x-access-token"
                                    ) {
                                        if (value.isNotBlank()) seenHeaders[lk] = value
                                    }
                                    post { persistLive() }
                                },
                            ),
                            "YanHook",
                        )
                        // 抖音不装写穿钩子：它会 patch document.cookie 的 setter，
                        // 属于页面级可见的干预，而 0.18.25 是干净的。不装也能落库 ——
                        // scanStorage() 每轮读一次 localStorage 就够。
                        // 抖音也直接进登录页。对照 0.18.25（确认能登进去的那版）的登录页源码,
                        // 它只做 loadUrl + 只读探针：不跳中间页、不清身份键、不清会话 cookie。
                        // 之前那趟 robots.txt 清理是我们自己加的手：清掉游客会话后站点会重发
                        // 一条新的游客 sessionid，与登录后签发的真会话落在不同 path 并存，
                        // 服务端取到游客那条就判未登录 —— 手加得越多，越登不进去。
                        loadUrl(spec.loginUrl)
                        webView = this
                    }
                },
            )
            }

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
                // 桌面版式被缩放后「登录」按钮只剩二十来像素，这个入口直接调它自己的 click()
                if (spec.tapLoginInPage) {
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
                            if (isDouyinLogin && !dyLogged) {
                                // 抖音：页面还挂着登录按钮，说明服务器根本没收这份会话。
                                // 以前这里只要看到 sessionid 就喊「已保存」，界面上一直显示成功，
                                // 而实际请求全被回 20003 —— 现在直接挡住并说清原因。
                                YLog.w("login", "抖音服务端未认这份会话，拒绝落库：$dyState")
                                savedHint = "服务端说这份会话没登录（p/w 见日志）· 先把短信验证码或扫码登录走完，再抓"
                            } else if (!signedIn()) {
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
                                // 新登录态进来，之前「已过期」的体检结论立刻作废，
                                // 否则退回内容源页还挂着旧红字
                                com.yanchi.music.core.auth.AuthProbe.invalidate(spec.sourceId)
                                savedHint = "已保存：Cookie ${cookie?.length ?: 0} 字符 · 存储 ${seenStorage.size} 项 · 头 ${seenHeaders.size} 项"
                                // 只打键名不打值：后面的解析器靠它确认关键凭据落在 Cookie 还是 localStorage
                                val cookieKeys = cookie?.split(';')?.map { it.trim().substringBefore('=').trim() }
                                    ?.filter { it.isNotEmpty() }?.take(20) ?: emptyList()
                                val storageKeys = seenStorage.keys.map { it.removePrefix("sess:") }.take(30)
                                YLog.i("login", "${spec.sourceId} 保存成功: cookie=${cookie?.length ?: 0} storage=${seenStorage.size} headers=${seenHeaders.size} host=${spec.cookieHost}")
                                YLog.i("login", "${spec.sourceId} cookieKeys=${cookieKeys.joinToString(",")}")
                                YLog.i("login", "${spec.sourceId} storageKeys=${storageKeys.joinToString(",")}")
                                YLog.i("login", "${spec.sourceId} 命中 required=${spec.requiredKeys.joinToString("/")} -> cookieHits=${hitKeys.joinToString(",")} storageHits=${storageHits.joinToString(",")}")
                                savedDone = true
                                if (spec.postSaveAccountProbe) {
                                    // 两件事一次问清：服务器认不认这个登录态（昵称就是认）、搜索通不通
                                    probeScope.launch {
                                        val who = io { LrtsProbe.who(cookie) }
                                        val search = io { LrtsProbe.search(cookie) }
                                        savedDetail = savedDetail + listOf(who, search)
                                        YLog.i("login", "${spec.sourceId} who: $who")
                                        YLog.i("login", "${spec.sourceId} search: $search")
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
                        if (savedDone) "已保存 · 返回内容源" else "抓取 Cookie / Token 并保存",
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
                            com.yanchi.music.core.auth.AuthProbe.invalidate(spec.sourceId)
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
 * 写穿桥：页面里三个写入点（`document.cookie`、`Storage.setItem`、`fetch` 头）
 * 一转手就把「这一条」交给原生。
 *
 * 只做搬运不做判断（判断在 [persistLive]）：它跑在 JavaBridge 线程上，
 * 任何阻塞都会直接拖慢页面自己的脚本。
 */
private class LoginWriteThrough(
    private val onCookie: (String) -> Unit,
    private val onStorage: (String, String) -> Unit,
    private val onStorageGone: (String) -> Unit,
    private val onHeader: (String, String) -> Unit,
) {

    @android.webkit.JavascriptInterface
    fun cookie(raw: String) = runCatching { onCookie(raw) }.let { }

    @android.webkit.JavascriptInterface
    fun storage(prefix: String, key: String, value: String) =
        runCatching { onStorage(prefix + key, value) }.let { }

    @android.webkit.JavascriptInterface
    fun storageGone(prefix: String, key: String) =
        runCatching { onStorageGone(prefix + key) }.let { }

    @android.webkit.JavascriptInterface
    fun header(name: String, value: String) =
        runCatching { onHeader(name, value) }.let { }
}
