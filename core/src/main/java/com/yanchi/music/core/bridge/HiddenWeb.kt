package com.yanchi.music.core.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.util.Collections
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * 隐藏 WebView 的调度器。
 *
 * 有两件事纯 HTTP 做不了，只能让真浏览器的 JS 现场算：
 *  1. 懒人听书的音频直链 —— `vb.stream.tencentmusic.com/long/...m4a?vkey=` 是腾讯长音频现场签出来的，
 *     web 端不提供取流接口（HTML 里连 vkey 都没有），只能在页面里点一下那一集，让页面自己发请求，再把 URL 抢下来。
 *  2. 抖音的 a_bogus 签名 —— 依赖 navigator/canvas 指纹，纯 Kotlin 复刻不了；
 *     但**在页面上下文里 fetch**是能过的：实测 `aweme/v1/web/tab/feed/` 返回 200、175KB、20 条 aweme_list，
 *     每条带 play_addr_h264 直链。
 *
 * 这里维持一个 1dp、透明、挂在窗口外的 WebView 容器（必须 attach 到窗口，JS 才会跑），
 * 每次任务临时建一个 WebView 塞进去，拿到结果就销毁，不在后台常驻。
 */
object HiddenWeb {

    private val main = Handler(Looper.getMainLooper())
    private val ready = CompletableDeferred<Unit>()
    private var container: FrameLayout? = null

    private const val UA_ANDROID =
        "Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    private const val UA_DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    fun bind(box: FrameLayout) {
        container = box
        if (!ready.isCompleted) {
            ready.complete(Unit)
            runCatching {
                val ua = WebSettings.getDefaultUserAgent(box.context)
                // WebView 的 UA 里 "Version/4.0" 是固定标识，真版本在 Chrome/ 后面
                val ver = Regex("Chrome/([0-9.]+)").find(ua)?.groupValues?.get(1) ?: "?"
                YLog.i("web", "系统 WebView 版本 $ver")
            }
        }
    }

    fun isReady(): Boolean = ready.isCompleted

    private suspend fun host(): FrameLayout {
        ready.await()
        return container ?: error("HiddenWeb 容器还没挂上")
    }

    /** 当前任务因 renderer 崩溃提前失败时，由回调置位 */
    @Volatile
    private var goneHook: (() -> Unit)? = null

    /** 抖音 feed 同一时刻只开一个 WebView：并发拉就是四个页面抢同一份网络和 CPU */
    private val dyGate = Mutex()
    @Volatile
    private var dyWaiting = 0

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWeb(ctx: Context, ua: String): WebView {
        val w = WebView(ctx)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.databaseEnabled = true
        w.settings.cacheMode = WebSettings.LOAD_DEFAULT
        w.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        w.settings.userAgentString = ua
        w.setBackgroundColor(0x00000000)
        return w
    }

    /** 把 CookieStore 里的登录态灌进 WebView（WebView 不认我们自己保存的那份） */
    private fun injectCookies(hostName: String) {
        val raw = CookieStore.cookieFor(hostName) ?: return
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        raw.split(';').forEach { part ->
            val kv = part.trim()
            if (kv.contains('=') && kv.isNotBlank()) cm.setCookie("https://$hostName/", kv)
        }
        cm.flush()
    }

    private fun cleanup(w: WebView?) {
        w ?: return
        runCatching {
            w.stopLoading()
            (w.parent as? FrameLayout)?.removeView(w)
            w.destroy()
        }
    }

    /**
     * 懒人听书取流：打开书页 → 点第 index 集 → 劫下腾讯音乐长音频那条 m4a。
     *
     * `res=<sectionId>`、`ttl=86400000`，所以拿到的 URL 24 小时有效，可以直接复用到播放器里。
     * 返回 null 表示这次没抢到（页面没加载完 / 该集要付费 / 没登录）。
     */
    suspend fun lrtsStream(bookId: String, index: Int): String? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(35_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, UA_ANDROID)
                var done = false
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        YLog.w("web", "WebView renderer 崩了 didCrash=${detail.didCrash()}（版本太老或页面太重）")
                        if (!done && cont.isActive) { done = true; cont.resume(null) }
                        cleanup(view)
                        return true
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val u = request.url.toString()
                        if (!done && u.contains("tencentmusic.com") && u.contains("/long/")) {
                            done = true
                            YLog.i("lrts", "劫到直链: ${u.take(100)}")
                            main.post {
                                if (cont.isActive) cont.resume(u)
                                cleanup(web)
                            }
                            // 给个空响应，别真把上百 MB 的音视频灌进内存
                            return WebResourceResponse("audio/mp4", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        // 章节列表是懒加载的：首屏只有 11 行，直接点第 30 集会点空。
                        // 所以每 700ms 试一次，点不到就先滚到底把后面的行加载出来，最多试 12 次。
                        var tries = 0
                        val js = "(function(){var a=document.querySelectorAll('.chapter-row');" +
                            "if(a.length>$index){a[$index].click();return 'click '+a.length;}" +
                            "window.scrollTo(0,document.body.scrollHeight);" +
                            "return 'scroll '+a.length})()"
                        val tick = object : Runnable {
                            override fun run() {
                                if (done || tries++ > 12) return
                                view.evaluateJavascript(js) { r ->
                                    YLog.i("lrts", "点集 $index 第 ${tries} 次 -> $r")
                                }
                                main.postDelayed(this, 700)
                            }
                        }
                        main.postDelayed(tick, 1500)
                    }

                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("lrts", "书页加载失败 $code $desc")
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        YLog.i("lrts", "打开 $url")
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("m.lrts.me")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl("https://m.lrts.me/book/$bookId")
            }
        }
    }

    /**
     * 抖音推荐流：页面里 fetch `aweme/v1/web/tab/feed/`，签名由页面自己的 webmssdk 算。
     * 返回原始 JSON（交给上层解析），null 表示没拿到（没登录 / 被风控）。
     *
     * 2026-12-15 真机日志暴露两个浪费：一次进视频流有 **8 个调用者**各要一份 feed
     * （`[douyin] feed 拿到 3127533 字节` 打了 8 遍），而且从「Cookie 已写入」到「feed 拿到」
     * 整整 19 秒。所以这里加 90 秒短缓存 + 排队后二次命中：一次现签只开一个 WebView 抓 3MB，
     * 其余调用者直接复用。直链有时效，到期才值得重签（`force` 由「重试/重签」路径显式传）。
     */
    suspend fun douyinFeedJson(count: Int = 20, force: Boolean = false): String? {
        if (!force) freshFeed()?.let {
            YLog.i("douyin", "feed 复用 ${(System.currentTimeMillis() - feedAt) / 1000}s 前的现签（不重抓）")
            return it
        }
        if (dyGate.isLocked) {
            dyWaiting++
            YLog.i("douyin", "已有现签在跑，这次排队等（第 ${dyWaiting} 个）")
        }
        return dyGate.withLock {
            dyWaiting = 0
            // 排队期间前一个调用者可能已经抓好，别再开第二个 WebView
            if (!force) freshFeed()?.let {
                YLog.i("douyin", "feed 排队结束，直接用前一次的现签")
                return@withLock it
            }
            val t0 = System.currentTimeMillis()
            val body = douyinFeedJsonInner(count)
            if (body != null) {
                feedBody = body
                feedAt = System.currentTimeMillis()
            }
            YLog.i(
                "douyin",
                "现签结束：${body?.length ?: 0} 字节，耗时 ${System.currentTimeMillis() - t0}ms",
            )
            body
        }
    }

    /** 现签结果短缓存（90s）。只在主线程/协程里被读，字段不跨线程写就别加锁了 */
    private const val FEED_TTL_MS = 90_000L
    private var feedAt = 0L
    private var feedBody: String? = null

    private fun freshFeed(): String? {
        val b = feedBody ?: return null
        return if (System.currentTimeMillis() - feedAt < FEED_TTL_MS) b else null
    }

    private suspend fun douyinFeedJsonInner(count: Int = 20): String? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(75_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, UA_ANDROID)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                goneHook = {
                    if (!done && cont.isActive) { done = true; cont.resume(null) }
                }
                // 不自拼请求（抖音会挂住外来 fetch），改成包一层它自己的 fetch/XHR，
                // 等页面自己发 tab/feed 时把响应截下来。签名仍旧是页面自己算的。
                val hookJs = com.yanchi.music.core.webview.DouyinHook.script(ctx)
                var scrollTick = 0
                // 页面从 ?recommend=1 跳到 /jingxuan 会再回调一次 onPageFinished，
                // 之前每次都重装 hook、重新起一个滚动定时器，于是日志里出现一身多份
                var installed = false
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        YLog.w("web", "WebView renderer 崩了 didCrash=${detail.didCrash()}（版本太老或页面太重）")
                        if (!done && cont.isActive) { done = true; cont.resume(null) }
                        cleanup(view)
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        YLog.i("douyin", "打开 $url")
                    }
                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "加载失败 $code $desc $failingUrl")
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (done) return
                        if (installed) {
                            YLog.i("douyin", "页面又完成一次 $url（已装过 hook，跳过）")
                            return
                        }
                        installed = true
                        YLog.i("douyin", "页面完成 $url，装 hook")
                        main.postDelayed({
                            view.evaluateJavascript(hookJs) { r -> YLog.i("douyin", "hook -> $r") }
                            // 页面自己不请求时靠滚动触发；抖音首页是瀑布流，滚一下才继续取
                            val tick = object : Runnable {
                                override fun run() {
                                    if (done || scrollTick++ > 8) return
                                    view.evaluateJavascript(
                                        "window.scrollBy(0,1600);(window.__yt_feeds||[]).length"
                                    ) { r -> YLog.i("douyin", "轻推 $scrollTick -> 已经截到 $r 组") }
                                    main.postDelayed(this, 4000)
                                }
                            }
                            main.postDelayed(tick, 2500)
                        }, 2500)
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("www.douyin.com")
                val ck = runCatching { CookieManager.getInstance().getCookie("https://www.douyin.com/")?.length ?: 0 }.getOrDefault(0)
                YLog.i("douyin", "Cookie 已写入 $ck 字符")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl("https://www.douyin.com/?recommend=1")

                // 轮询全局数组，拿到一整份 JSON 就回传
                main.post(object : Runnable {
                    private var ticks = 0
                    override fun run() {
                        if (done) return
                        if (ticks++ > 55) {
                            done = true
                            YLog.w("douyin", "超时：没等到页面自己发出的 module/feed 响应")
                            if (cont.isActive) cont.resume(null)
                            cleanup(web)
                            return
                        }
                        web.evaluateJavascript("(window.__yt_feeds||[])[0]||''") { raw ->
                            val s = runCatching {
                                org.json.JSONTokener(raw ?: "null").nextValue() as? String
                            }.getOrNull()
                            if (!s.isNullOrBlank() && s.length > 2000) {
                                done = true
                                YLog.i("douyin", "feed 拿到 ${s.length} 字节")
                                if (cont.isActive) cont.resume(s)
                                cleanup(web)
                            }
                        }
                        if (!done) main.postDelayed(this, 1200)
                        else goneHook = null
                    }
                }.also { main.postDelayed(it, 1500) })
            }
        }
    }

    /**
     * 抖音「签名 URL 截取 + 原生复放」。
     *
     * 为什么这么做：抖音 web 的每条接口要 `a_bogus`（214 字符，随 query 算，在页面自己的
     * webmssdk 里），Kotlin 侧不复刻也不调它的内部函数。但 2026-12-15 实测发现一条少走弯路的路：
     * **页面自己发出的那条 URL 可以被 OkHttp 原样复放**（同 cookie、同 UA、同 Referer），
     * 复放结果和浏览器里一模一样 —— 而且它只绑 path 和部分参数，`cursor`/`count` 改了照样过。
     *
     * 实测（宿主机 curl 复放）：
     *  - `aweme/v1/web/comment/list`（cursor=0/count=5）→ 200 / 31,963B / total=10196 / 5 条；
     *  - 把 `cursor=5&count=20` 改掉 → 仍 200 / status=0 / 20 条，首条正好是第 6 条；
     *  - `aweme/v1/web/aweme/post` → 200 / 2,121,734B / 21 条 / has_more=1；
     *  - `aweme/v1/web/user/profile/other` → 200 / 13,121B / 粉丝 7,921,542。
     *
     * 所以要做的只有一件：**让页面把那条 URL 发出来**，然后我们把响应体拿回来。
     * [matches] 是 URL 片段（如 `comment/list`），[clickJs] 是页面加载完后补的一次 JS 点击
     * （抖音的评论要人点一下才请求），[mobileUa] 决定用手机还是桌面 UA。
     */
    suspend fun douyinSigned(
        pageUrl: String,
        matches: List<String>,
        waitMs: Long = 70_000,
        clickJs: String? = null,
        mobileUa: Boolean = false,
    ): Pair<String, String>? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(waitMs + 30_000) {
            suspendCancellableCoroutine<Pair<String, String>?> { cont ->
                val web = makeWeb(ctx, if (mobileUa) UA_ANDROID else UA_DESKTOP)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                val grabbed = Collections.synchronizedList(ArrayList<String>())
                val tried = HashSet<String>()
                var done = false
                var pages = 0
                fun finish(v: Pair<String, String>?) {
                    if (done) return
                    done = true
                    if (cont.isActive) cont.resume(v)
                    cleanup(web)
                }
                // 页面自己发出的请求，URL 里已经带齐 a_bogus/msToken/verifyFp
                val client = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        YLog.w("douyin", "WebView renderer 崩了 didCrash=${detail.didCrash()}（截取中断）")
                        finish(null)
                        return true
                    }
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val u = request.url.toString()
                        if (matches.any { u.contains(it) }) grabbed.add(u)
                        return null
                    }
                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        pages++
                        YLog.i("douyin", "打开 $url")
                    }
                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "加载失败 $code $desc")
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        YLog.i("douyin", "页面完成 $url（第 $pages 次）")
                        if (clickJs != null) {
                            main.postDelayed({
                                view.evaluateJavascript(clickJs) { r ->
                                    YLog.i("douyin", "补点击 -> ${(r ?: "null").take(60)}")
                                }
                            }, 2500)
                        }
                    }
                }
                web.webViewClient = client
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("www.douyin.com")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl(pageUrl)

                val ua = web.settings.userAgentString
                val ck = runCatching {
                    android.webkit.CookieManager.getInstance().getCookie("https://www.douyin.com/")
                }.getOrNull().orEmpty()
                YLog.i("douyin", "页面就绪，等它自己发 ${matches.joinToString("/")}（cookie ${ck.length} 字符）")

                // 每 1.2s 试一次：抓到的新 URL 逐条复放，谁先给出像样的 JSON 就用谁
                main.post(object : Runnable {
                    private var ticks = 0
                    private var busy = false
                    override fun run() {
                        if (done) return
                        if (ticks++ > (waitMs / 1200)) {
                            YLog.w("douyin", "超时：页面没发出 ${matches.joinToString("/")} 请求")
                            finish(null)
                            return
                        }
                        val pending = synchronized(grabbed) { grabbed.toList() }.filter { it !in tried }
                        if (pending.isEmpty() || busy) {
                            main.postDelayed(this, 1200)
                            return
                        }
                        val u = pending.first()
                        tried.add(u)
                        busy = true
                        YLog.i("douyin", "截到请求，复放：${u.substringAfter("?").take(60)}")
                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                            val body = runCatching {
                                Http.call(
                                    u,
                                    headers = mapOf(
                                        "User-Agent" to ua,
                                        "Referer" to "https://www.douyin.com/",
                                        "Cookie" to ck,
                                        "Accept" to "application/json, text/plain, */*",
                                    ),
                                    raw = true,
                                ) { resp -> if (resp.isSuccessful) resp.body.string() else null }
                            }.getOrNull()
                            busy = false
                            if (!body.isNullOrBlank() && body.length > 300 && !body.startsWith("{\"status_code\":5")) {
                                YLog.i("douyin", "复放成功 ${body.length} 字节")
                                finish(u to body)
                            } else {
                                YLog.w("douyin", "这条复放没数据（${body?.length ?: -1} 字节），换下一条")
                            }
                        }
                    }
                }.also { main.postDelayed(it, 2000) })
            }
        }
    }

    /**
     * 手动跑一份现签脚本：打开抖音首页 → 注入这段 JS → 每 3.5 秒轻推一次。
     * 结果不靠 evaluateJavascript 回调带回来（页面忙时它会回 null），而是让页面把
     * 整段报告写进 document.title，这里隔两秒读 WebView 的 title。Kotlin 只负责搬运。
     */
    suspend fun douyinProbe(js: String, seconds: Int = 40, mobileUa: Boolean = false): String =
        withContext(Dispatchers.Main) {
            val box = host()
            val ctx = box.context.applicationContext
            withTimeoutOrNull(seconds * 1000L + 20_000L) {
                suspendCancellableCoroutine<String> { cont ->
                    val web = makeWeb(ctx, if (mobileUa) UA_ANDROID else UA_DESKTOP)
                    var done = false
                    var pages = 0
                    var reply = "未注入"
                    var push = 0
                    var ckInfo = "Cookie 未取到"
                    var head = ""
                    // 报告走 console 通道（onConsoleMessage），分片发、收齐再拼。
                    // 不靠 evaluateJavascript 的返回值：页面主线程忙或正在跳转时那边会回 null。
                    val parts = LinkedHashMap<Int, String>()
                    var wantParts = 0
                    fun finish(msg: String) {
                        if (done) return
                        done = true
                        YLog.i("hook", "手动现签: $msg")
                        if (cont.isActive) cont.resume(msg)
                        cleanup(web)
                    }
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            val s = m.message() ?: return true
                            if (!s.startsWith("YT|")) return true
                            val seg = s.split('|', limit = 4)
                            if (seg.size == 4) {
                                val k = seg[1].toIntOrNull() ?: return true
                                wantParts = seg[2].toIntOrNull() ?: wantParts
                                parts[k] = seg[3]
                                if (wantParts > 0 && parts.size >= wantParts) {
                                    val full = (1..wantParts).mapNotNull { parts[it] }.joinToString("")
                                    finish(head + full)
                                }
                            }
                            return true
                        }
                    }
                    fun snap(prefix: String) {
                        if (done) return
                        head = "$prefix｜页面完成 $pages 次｜$ckInfo｜"
                        web.evaluateJavascript(
                            "(function(){var q=window.__yt_reqs||[];" +
                                "var reqs=q.filter(function(x){return String(x).indexOf('REQ ')===0}).map(function(x){return String(x).slice(4).split('?')[0]});" +
                                "var fd=reqs.filter(function(x){return x.indexOf('feed')>=0});" +
                                "var d=q.filter(function(x){return String(x).charAt(0)==='D'});" +
                                "var r='页面 '+String(location.href)+'|hook '+(window.__yt_hooked?1:0)+" +
                                "'|组 '+((window.__yt_feeds||[]).length)+'|req '+reqs.length+'|含feed '+fd.length+'：'+fd.slice(0,5).join(' , ')+" +
                                "'|各类 '+reqs.slice(0,8).join(' , ')+'|diag '+(d[d.length-1]||'-')+" +
                                "'|vw '+window.innerWidth+'x'+window.innerHeight+'|vis '+String(document.visibilityState);" +
                                "var n=Math.ceil(r.length/300);" +
                                "for(var k=0;k<n;k++){console.log('YT|'+(k+1)+'|'+n+'|'+r.slice(k*300,(k+1)*300));}" +
                                "document.title='YT|'+r;" +
                                "return 'sent';})()"
                        ) { r -> YLog.i("hook", "报告发送 -> $r") }
                        main.postDelayed({
                            if (!done) {
                                val t = runCatching { web.title }.getOrNull().orEmpty()
                                val body = if (t.startsWith("YT|")) t.removePrefix("YT|")
                                else "读不到报告（console 和 title 都没回来）"
                                finish(head + body)
                            }
                        }, 4000)
                    }
                    web.webViewClient = object : WebViewClient() {
                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail,
                        ): Boolean {
                            if (!done && cont.isActive) {
                                done = true
                                cont.resume("WebView 崩了 didCrash=${detail.didCrash()}（WebView 太老，升级或换机）")
                            }
                            cleanup(view)
                            return true
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            pages++
                        }

                        override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                            YLog.w("hook", "页面错误 $code $desc")
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (done) return
                            main.postDelayed({
                                view.evaluateJavascript(js) { r ->
                                    reply = (r ?: "null").let { if (it.length > 40) it.take(40) + "…" else it }
                                }
                                val tick = object : Runnable {
                                    override fun run() {
                                        if (done) return
                                        if (push++ > seconds / 4) {
                                            snap("注入 $reply｜${seconds}s 内没截到 feed")
                                            return
                                        }
                                        view.evaluateJavascript(
                                            "window.scrollBy(0,1600);(window.__yt_feeds||[]).length"
                                        ) { r ->
                                            val n = (r ?: "").trim().toIntOrNull() ?: 0
                                            if (n > 0) snap("注入 $reply｜截到 $n 组")
                                            else main.postDelayed(this, 3500)
                                        }
                                    }
                                }
                                main.postDelayed(tick, 2500)
                            }, 2500)
                        }
                    }
                    cont.invokeOnCancellation { cleanup(web) }
                    injectCookies("www.douyin.com")
                    val ckRaw = runCatching {
                        CookieManager.getInstance().getCookie("https://www.douyin.com/")
                    }.getOrNull() ?: ""
                    val loginKeys = listOf("sessionid", "sid_guard", "uid_tt", "passport_csrf_token")
                    val hit = loginKeys.filter { ckRaw.contains("$it=") }
                    ckInfo = "Cookie ${ckRaw.length} 字符·登录字段 ${hit.size}/${loginKeys.size}" +
                        if (hit.isEmpty()) "" else "（${hit.joinToString("/")}）"
                    YLog.i("hook", "注入后 $ckInfo，UA=${if (mobileUa) "手机" else "桌面"}")
                    box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                    web.loadUrl("https://www.douyin.com/?recommend=1")
                    main.postDelayed({
                        if (!done) snap("注入 $reply｜超时 ${seconds}s")
                    }, seconds * 1000L + 5000L)
                }
            } ?: "整体超时：WebView 没在限定时间内给结果"
        }

    /**
     * evaluateJavascript 回来的是带转义的 JSON 字符串字面量。
     * 这里做一遍反转义：\" -> " 、\\n -> 换行、\\\\ -> \。
     * （WebView 拼的转义规则就这几条，转完交给 kotlinx.json 解）
     */
    private fun decodeNative(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '"' -> { sb.append('"'); i += 2; continue }
                    '\\' -> { sb.append('\\'); i += 2; continue }
                    'n' -> { sb.append('\n'); i += 2; continue }
                    'r' -> { sb.append('\r'); i += 2; continue }
                    't' -> { sb.append('\t'); i += 2; continue }
                    'u' -> {
                        if (i + 5 < s.length) {
                            runCatching { sb.append(s.substring(i + 2, i + 6).toInt(16).toChar()) }
                            i += 6; continue
                        }
                        sb.append(n); i += 2; continue
                    }
                    else -> { sb.append(c); i += 1; continue }
                }
            }
            sb.append(c); i += 1
        }
        return sb.toString()
    }
}
