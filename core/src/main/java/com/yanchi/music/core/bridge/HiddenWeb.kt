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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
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
    // ------------------------------------------------------------------
    // 抖音签名池（2026-12-16 实测重写）
    //
    // 之前记录「feed 的 module/feed 不可原生复放、只能 hook 读响应体」，那其实是**方法用错**：
    // 这条 path 只收 POST，一路 GET 当然回 404 `Unsupported path(Janus)`。改 POST 后
    // 同一条 URL 连发 5 次全 200（683/638/659/697/721 KB，每次 47~48 条）。
    //
    // 四个接口的宽松度也重测过（跨接口借签名）：
    //  - comment/list：a_bogus 谁的都行、msToken 可以没有、aweme_id/cursor/count 随便改 → 全局一份；
    //  - module/feed：吃 comment 的签名照样 200（refresh_index 1/2/3 连发三次，每次 12 条）→ 零开页；
    //  - user/profile/other：a_bogus 必须自己那条、msToken 必须有，换 sec_user_id 回 0 字节 → 每人一份；
    //  - aweme/post：a_bogus 绑整条 query，改一个字 403 Argus → 每页一份。
    // ------------------------------------------------------------------

    /** 抖音签名统一 30 分钟（一处改，全链路跟着变） */
    const val DY_SIGN_TTL_MS = 30 * 60 * 1000L

    /** 一条截到的签名 URL + 它的方法（feed 是 POST，其余 GET） */
    class DySign(val url: String, val method: String, val at: Long)

    private val dySigns = java.util.concurrent.ConcurrentHashMap<String, DySign>()

    /** 30 分钟内可用的签名（[key] 是 URL 片段，如 `comment/list`；过期或没有就返回 null） */
    fun dySigned(key: String): DySign? = dySigns[key]?.let {
        if (System.currentTimeMillis() - it.at < DY_SIGN_TTL_MS) it else null
    }

    private fun rememberDySign(key: String, url: String, method: String) {
        dySigns[key] = DySign(url, method, System.currentTimeMillis())
    }

    /** feed 独有、必须补的 4 个参数（实测最小集；环境参数和签名从签名 URL 照搬就够了） */
    private val DY_FEED_ADD = listOf(
        "module_id" to "3003101",
        "refer_type" to "10",
        "pull_type" to "0",
        "use_lite_type" to "2",
    )

    /** 借别人的签名 URL 拼 feed 时要剔掉的业务参数（这些是 comment/profile/post 自己的） */
    private val DY_OTHER_KEYS = listOf(
        "aweme_id", "cursor", "item_type", "whale_cut_token", "cut_version", "rcFT",
        "sec_user_id", "publish_video_strategy_type", "personal_center_strategy",
        "profile_other_record_enable", "land_to", "source",
        "max_cursor", "locate_query", "show_live_replay_strategy", "need_time_list",
        "time_list_query", "timestamp", "x-secsdk-web-signature", "from_user_page",
        "module_id", "refer_type", "pull_type", "use_lite_type", "refresh_index",
        "pre_log_id", "pre_item_ids", "pre_room_ids", "pre_item_from",
        "presented_ids", "filterGids", "refer_id", "tag_id",
        "awemePcRecRawData", "Seo-Flag", "install_time", "xigua_user",
    )

    /** 抖音 POST 复放必须带的头：缺 Origin/Content-Type 会被判 blocked（实测只回 7 字节） */
    private val DY_POST_HEADERS = mapOf(
        "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
        "Origin" to "https://www.douyin.com",
    )

    /** 一条抖音请求的原生复放：GET 原样；POST 补头 + 空 body */
    suspend fun dyReplay(
        url: String,
        method: String = "GET",
        ua: String = UA_DESKTOP,
        cookie: String = "",
        referer: String = "https://www.douyin.com/",
    ): String? = runCatching {
        Http.call(
            url,
            headers = buildMap {
                put("User-Agent", ua)
                if (cookie.isNotBlank()) put("Cookie", cookie)
                put("Referer", referer)
                put("Accept", "application/json, text/plain, */*")
                if (method.equals("POST", true)) DY_POST_HEADERS.forEach { (k, v) -> put(k, v) }
            },
            body = if (method.equals("POST", true)) {
                "".toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())
            } else {
                null
            },
            raw = true,
        ) { resp -> if (resp.isSuccessful) resp.body.string() else null }
    }.getOrNull()

    /** refresh_index 自增：同一条签名反复拉，靠它换一批内容（实测服务端只认它变没变） */
    private var feedRefresh = 0

    /**
     * 零开页拿 feed：拿签名池里的 URL 当模板，把 path 换成 `module/feed`、剔掉源接口的业务参数、
     * 补 4 个 feed 参数，POST 出去。
     *
     * 关键细节：**逐 token 字符串级处理**，不对 query 做 decode/re-encode —— a_bogus 里带 `/`、`+`，
     * 过一遍 Uri 编解码就会被改坏。
     */
    private suspend fun feedByPool(count: Int, cookie: String): String? {
        val src = dySigned("module/feed") ?: dySigned("comment/list") ?: return null
        val raw = src.url
        val path = raw.substringBefore("?")
        if (!path.contains("/aweme/")) return null
        val query = raw.substringAfter("?", "")
        val toks = query.split("&").filter { it.isNotBlank() }
        val rebuilt = StringBuilder()
        var hasCount = false
        for (t in toks) {
            val k = t.substringBefore("=")
            when {
                k == "count" -> {
                    rebuilt.append("count=").append(count).append('&')
                    hasCount = true
                }
                k in DY_OTHER_KEYS -> Unit
                else -> rebuilt.append(t).append('&')
            }
        }
        if (!hasCount) rebuilt.append("count=").append(count).append('&')
        rebuilt.append("refresh_index=").append(++feedRefresh).append('&')
        DY_FEED_ADD.forEach { (k, v) -> rebuilt.append(k).append('=').append(v).append('&') }
        val url = "https://www.douyin.com/aweme/v2/web/module/feed/?" + rebuilt.trimEnd('&')
        val body = dyReplay(url, "POST", UA_DESKTOP, cookie) ?: return null
        val code = runCatching { org.json.JSONObject(body).optInt("status_code", -1) }.getOrNull() ?: return null
        if (code != 0 || !body.contains("\"aweme_list\"")) return null
        YLog.i("douyin", "feed 走签名池 POST 复放（没开页面）：${body.length} 字节")
        return body
    }

    suspend fun douyinFeedJson(
        count: Int = 20,
        force: Boolean = false,
        /**
         * true = 不走「30 分钟内的同一份 body」缓存，但仍然走签名池。
         * 视频流翻页必须用它：签名能复用 30 分钟，**内容不能** —— 不换 refresh_index 拿回来的
         * 是同一批 12 条，翻页会看着像"没加载下一页"。
         */
        fresh: Boolean = false,
    ): String? {
        if (!force && !fresh) freshFeed()?.let {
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
            if (!force && !fresh) freshFeed()?.let {
                YLog.i("douyin", "feed 排队结束，直接用前一次的现签")
                return@withLock it
            }
            val t0 = System.currentTimeMillis()
            // 先走零开页快路：签名池里有 comment/feed 的签名就能直接 POST 复放。
            // 这条实测过 3 次（refresh_index=1/2/3 全 200、每次 12 条），失败了才退到 hook。
            val ck = withContext(Dispatchers.Main) {
                runCatching {
                    android.webkit.CookieManager.getInstance().getCookie("https://www.douyin.com/")
                }.getOrNull().orEmpty()
            }
            feedByPool(count, ck)?.let {
                feedBody = it
                feedAt = System.currentTimeMillis()
                YLog.i("douyin", "feed 复用签名池，${System.currentTimeMillis() - t0}ms（本次没开页面）")
                return@withLock it
            }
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

    /** 现签结果缓存：和签名池统一 30 分钟（一条签名在 30 分钟内可反复换 refresh_index 拉） */
    private const val FEED_TTL_MS = DY_SIGN_TTL_MS
    private var feedAt = 0L
    private var feedBody: String? = null

    private fun freshFeed(): String? {
        val b = feedBody ?: return null
        return if (System.currentTimeMillis() - feedAt < FEED_TTL_MS) b else null
    }

    /**
     * 抖音推荐流：页面在站内自己发 `module/feed`（实测桌面 UA 带登录态 +6.2s 就发），
     * 这条 path **不能原生复放** —— 原样 GET 返回 404 `Unsupported path(Janus)`，
     * 只能靠页面内包它自己的 fetch/XHR、把响应体读出来。所以这里就以 hook 为准。
     *
     * 2026-12-15 两个改动：
     *  - hook 的注入从「onPageFinished 再等 2.5s」提前到「onPageStarted 后 800ms 先试一次」，
     *    否则首屏那条 feed 早就发完了，只能等滚动触发的下一次（旧逻辑实测 37s 才放弃）；
     *  - `shouldInterceptRequest` 只用来记「页面第一次发 feed 是第几毫秒」和「这个 path 不可复放」，
     *    拿它做复放是错的（已实测 404），留日志是为了以后判断慢在哪一段。
     */
    private suspend fun douyinFeedJsonInner(count: Int = 20): String? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        val t0 = System.currentTimeMillis()
        withTimeoutOrNull(27_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, UA_ANDROID)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var firstFeedAt = -1L
                goneHook = { if (!done && cont.isActive) { done = true; cont.resume(null) } }
                fun finish(s: String?, why: String) {
                    if (done) return
                    done = true
                    goneHook = null
                    YLog.i("douyin", "feed 结束（$why）：${s?.length ?: 0} 字节")
                    if (cont.isActive) cont.resume(s)
                    cleanup(web)
                }
                val hookJs = com.yanchi.music.core.webview.DouyinHook.script(ctx)
                var installed = false
                var scrollTick = 0

                fun installHook(view: WebView, whenTag: String) {
                    if (installed || done) return
                    view.evaluateJavascript(hookJs) { r ->
                        val ok = (r ?: "").contains("hooked")
                        YLog.i("douyin", "$whenTag 注入 hook -> ${r?.take(40)}")
                        if (ok) installed = true
                    }
                }

                fun startScroll(view: WebView) {
                    val tick = object : Runnable {
                        override fun run() {
                            if (done || scrollTick++ > 10) return
                            view.evaluateJavascript(
                                "window.scrollBy(0,1600);(window.__yt_feeds||[]).length"
                            ) { r -> YLog.i("douyin", "轻推 $scrollTick -> 已经截到 $r 组") }
                            main.postDelayed(this, 1800)
                        }
                    }
                    main.postDelayed(tick, 1200)
                }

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
                        if (u.contains("/tab/feed") || u.contains("/module/feed")) {
                            // 顺手存进签名池：feed 是 POST，拿到一条之后 30 分钟内都不用再开页面
                            rememberDySign("module/feed", u, request.method)
                            if (firstFeedAt < 0) {
                                firstFeedAt = System.currentTimeMillis() - t0
                                YLog.i(
                                    "douyin",
                                    "页面首次发 feed +${firstFeedAt}ms（${request.method} ${u.substringBefore("?")}）→ 已存签名池",
                                )
                            }
                        }
                        return null
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        YLog.i("douyin", "打开 $url")
                        // 首屏 feed 在 onPageFinished 之前就发了，提前把 hook 挂上
                        main.postDelayed({ installHook(view, "早期") }, 800)
                    }
                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "加载失败 $code $desc $failingUrl")
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (done) return
                        if (!installed) installHook(view, "页面完成")
                        if (scrollTick == 0) startScroll(view)
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("www.douyin.com")
                val ck = runCatching {
                    android.webkit.CookieManager.getInstance().getCookie("https://www.douyin.com/")
                }.getOrNull().orEmpty()
                YLog.i("douyin", "Cookie 已写入 ${ck.length} 字符")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl("https://www.douyin.com/?recommend=1")

                // 每 600ms 一轮，只读页面 hook 截到的响应体
                main.post(object : Runnable {
                    private var ticks = 0
                    override fun run() {
                        if (done) return
                        if (ticks++ > 42) {
                            finish(null, "超时 ${ticks * 600}ms 没截到 feed（页面首次发请求=${if (firstFeedAt < 0) "从没发" else "+${firstFeedAt}ms"}）")
                            return
                        }
                        web.evaluateJavascript("(window.__yt_feeds||[])[0]||''") { raw ->
                            val s = runCatching {
                                org.json.JSONTokener(raw ?: "null").nextValue() as? String
                            }.getOrNull()
                            if (!s.isNullOrBlank() && s.length > 2000) {
                                finish(s, "hook 截到")
                            }
                        }
                        if (!done) main.postDelayed(this, 600)
                    }
                }.also { main.postDelayed(it, 400) })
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
        waitMs: Long = 30_000,
        clickJs: String? = null,
        mobileUa: Boolean = false,
    ): Triple<String, String, String>? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(waitMs + 30_000) {
            suspendCancellableCoroutine<Triple<String, String, String>?> { cont ->
                val web = makeWeb(ctx, if (mobileUa) UA_ANDROID else UA_DESKTOP)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                val grabbed = Collections.synchronizedList(ArrayList<String>())
                // 每条请求的方法：feed 是 POST，其余 GET —— 复放时必须按原方法发，否则 404
                val methods = Collections.synchronizedMap(HashMap<String, String>())
                // 页面原请求的 Referer：复放时照抄。实测 user/profile/other 用首页 Referer 复放
                // 会回 status_code=2，用页面自己的 URL 当 Referer 才是原样的请求上下文
                val referers = Collections.synchronizedMap(HashMap<String, String>())
                val tried = HashSet<String>()
                var done = false
                var pages = 0
                val t0 = System.currentTimeMillis()
                fun finish(v: Triple<String, String, String>?) {
                    if (done) return
                    done = true
                    YLog.i(
                        "douyin",
                        "现签结束：${v?.second?.length ?: 0} 字节，耗时 ${System.currentTimeMillis() - t0}ms" +
                            "（页面完成 $pages 次）",
                    )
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
                        if (matches.any { u.contains(it) }) {
                            grabbed.add(u)
                            methods[u] = request.method
                            runCatching {
                                request.requestHeaders?.forEach { (k, v) ->
                                    if (k.equals("Referer", true) && v.isNotBlank()) referers[u] = v
                                }
                            }
                        }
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
                    private var fails = 0
                    override fun run() {
                        if (done) return
                        if (ticks++ > (waitMs / 700)) {
                            YLog.w("douyin", "超时：页面没发出 ${matches.joinToString("/")} 请求")
                            finish(null)
                            return
                        }
                        val pending = synchronized(grabbed) { grabbed.toList() }.filter { it !in tried }
                        if (pending.isEmpty() || busy) {
                            main.postDelayed(this, 700)
                            return
                        }
                        val u = pending.first()
                        tried.add(u)
                        busy = true
                        YLog.i("douyin", "截到请求，复放：${u.substringAfter("?").take(60)}")
                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                            val m = methods[u] ?: "GET"
                            val body = dyReplay(
                                url = u,
                                method = m,
                                ua = ua,
                                cookie = ck,
                                referer = referers[u] ?: "https://www.douyin.com/",
                            )
                            busy = false
                            if (!body.isNullOrBlank() && body.length > 300 && !body.startsWith("{\"status_code\":5")) {
                                YLog.i("douyin", "复放成功 ${body.length} 字节（$m）")
                                // 存进签名池：同 path 之后 30 分钟内零开页复用
                                rememberDySign(matches.first(), u, m)
                                finish(Triple(u, body, m))
                            } else {
                                fails++
                                // 页面发了好几条都复放不出数据，通常是被风控或登录态失效：
                                // 别硬等满 waitMs（以前默认 70s，白等一轮）
                                if (fails >= 3) {
                                    YLog.w("douyin", "连续 $fails 条复放都没数据，提前结束（不等满 ${waitMs}ms）")
                                    finish(null)
                                } else {
                                    YLog.w("douyin", "这条复放没数据（${body?.length ?: -1} 字节），第 $fails 次，换下一条")
                                }
                            }
                        }
                    }
                }.also { main.postDelayed(it, 700) })
            }
        }
    }

    /**
     * 抖音投稿翻页：`aweme/post` 的 a_bogus 跟整条 query 绑死，改 `max_cursor` 一个字就 403
     * （实测 `Blocked by ArgusSecurityPlugin Sign Invalid`），所以第 2 页起没有别的取法 ——
     * 只能打开用户主页、自己往下滚，把它发出的那条（`max_cursor` 非 0）截下来，验通了才存池。
     *
     * 一次开页页面通常会连发好几页，所以这里按 cursor 分组全收；池 key = `post:<sec_uid>:<cursor>`。
     * 返回存成功的条数（0 表示这一趟什么都没拿到，界面上就该停住而不是空转）。
     */
    suspend fun douyinCollectPosts(secUid: String, want: Int = 3, waitMs: Long = 30_000): Int? =
        withContext(Dispatchers.Main) {
            val box = host()
            val ctx = box.context.applicationContext
            withTimeoutOrNull(waitMs + 20_000) {
                suspendCancellableCoroutine<Int> { cont ->
                    val web = makeWeb(ctx, UA_DESKTOP)
                    android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                    val seen = Collections.synchronizedList(ArrayList<String>())
                    val checked = Collections.synchronizedSet(HashSet<String>())
                    val stored = java.util.concurrent.atomic.AtomicInteger(0)
                    var done = false
                    var pages = 0
                    val t0 = System.currentTimeMillis()
                    var ua = UA_DESKTOP
                    var ck = ""
                    val pageReferer = "https://www.douyin.com/user/$secUid"
                    fun finish(why: String) {
                        if (done) return
                        done = true
                        YLog.i(
                            "douyin",
                            "投稿翻页收集结束（$why）：存下 ${stored.get()} 条，" +
                                "耗时 ${System.currentTimeMillis() - t0}ms",
                        )
                        if (cont.isActive) cont.resume(stored.get())
                        cleanup(web)
                    }
                    val client = object : WebViewClient() {
                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail,
                        ): Boolean {
                            finish("renderer 崩了")
                            return true
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val u = request.url.toString()
                            if (u.contains("/aweme/post/") && u.contains("max_cursor=")) {
                                if (u !in checked) seen.add(u)
                            }
                            return null
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            pages++
                            ua = view.settings.userAgentString ?: UA_DESKTOP
                            ck = runCatching {
                                android.webkit.CookieManager.getInstance()
                                    .getCookie("https://www.douyin.com/")
                            }.getOrNull().orEmpty()
                            YLog.i("douyin", "作者页完成（第 $pages 次），开始往下滚催投稿")
                        }
                    }
                    web.webViewClient = client
                    cont.invokeOnCancellation { cleanup(web) }
                    injectCookies("www.douyin.com")
                    box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                    web.loadUrl(pageReferer)

                    main.post(object : Runnable {
                        private var ticks = 0
                        private var busy = false
                        override fun run() {
                            val self = this
                            if (done) return
                            if (ticks++ > (waitMs / 900)) {
                                finish("超时")
                                return
                            }
                            if (busy) {
                                main.postDelayed(self, 900)
                                return
                            }
                            val pending = synchronized(seen) { seen.toList() }
                                .filter { it !in checked }
                            if (pending.isEmpty()) {
                                // 页面还没发出新的 post 请求：滚到底，让它自己加载下一页
                                web.evaluateJavascript(
                                    "window.scrollTo(0,document.body.scrollHeight);document.body.scrollHeight",
                                ) { h -> YLog.i("douyin", "滚到底（$h）催投稿下一页") }
                                main.postDelayed(self, 900)
                                return
                            }
                            val u = pending.first()
                            checked.add(u)
                            val cur = cursorOfUrl(u) ?: run {
                                main.postDelayed(self, 900)
                                return
                            }
                            busy = true
                            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                val body = dyReplay(u, "GET", ua, ck, pageReferer)
                                busy = false
                                if (!body.isNullOrBlank() && body.length > 300 &&
                                    body.contains("aweme_list")
                                ) {
                                    rememberDySign("post:$secUid:$cur", u, "GET")
                                    val n = stored.incrementAndGet()
                                    YLog.i(
                                        "douyin",
                                        "投稿第 $n 页验通：max_cursor=$cur ${body.length} 字节",
                                    )
                                    if (stored.get() >= want) finish("够 $want 页") else main.postDelayed(self, 600)
                                } else {
                                    YLog.w(
                                        "douyin",
                                        "这条投稿 URL 复放没数据（${body?.length ?: -1}），继续滚",
                                    )
                                    main.postDelayed(self, 600)
                                }
                            }
                        }
                    }.also { main.postDelayed(it, 900) })
                }
            }
        }

    /** 从投稿 URL 里读 max_cursor；读不到就当这条废掉 */
    private fun cursorOfUrl(url: String): Long? = runCatching {
        Regex("max_cursor=([0-9]+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
    }.getOrNull()

    /**
     * 抖音搜索：**没有可复用的签名** —— 搜索的 a_bogus 跟 keyword 绑在一起，换一个词就废。
     * 所以只能开搜索页让页面自己搜，hook 读它自己的响应体（`DouyinHook.SEARCH`）。
     *
     * [kind] 传 `video` / `general`；返回页面那条 search 响应的原始 JSON（解析在调用方）。
     */
    suspend fun douyinSearchJson(
        keyword: String,
        kind: String = "video",
        waitMs: Long = 22_000,
    ): String? = dyGate.withLock { douyinSearchJsonInner(keyword, kind, waitMs) }

    /** 搜索页会独占那个隐藏 WebView，所以和 feed 共用同一把闸，免得两个页面互相踩 */
    private suspend fun douyinSearchJsonInner(
        keyword: String,
        kind: String,
        waitMs: Long,
    ): String? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        val pageUrl = "https://www.douyin.com/search/" + android.net.Uri.encode(keyword) +
            "?type=" + kind
        withTimeoutOrNull(waitMs + 15_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, UA_ANDROID)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var pages = 0
                var lastSend = -99
                var ticks = 0
                val parts = LinkedHashMap<Int, String>()
                var want = 0
                val t0 = System.currentTimeMillis()
                fun finish(v: String?, why: String) {
                    if (done) return
                    done = true
                    YLog.i(
                        "douyin",
                        "搜索「$keyword」结束（$why）：${v?.length ?: 0} 字节，" +
                            "耗时 ${System.currentTimeMillis() - t0}ms",
                    )
                    if (cont.isActive) cont.resume(v)
                    cleanup(web)
                }
                // 响应体可能几十 KB：走 console 分片回传，不靠 evaluateJavascript 的返回值
                fun send() {
                    if (done) return
                    web.evaluateJavascript(
                        "(function(){var a=window.__yt_search||[];if(!a.length)return '0';" +
                            "var t=a[a.length-1];var n=Math.ceil(t.length/400);" +
                            "for(var k=0;k<n;k++){console.log('YS|'+(k+1)+'|'+n+'|'+t.slice(k*400,(k+1)*400));}" +
                            "return String(n);})()",
                    ) { r -> YLog.i("douyin", "搜索分片发送 -> ${(r ?: "null").take(12)}") }
                }
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        val s = m.message() ?: return true
                        if (!s.startsWith("YS|")) return true
                        val seg = s.split('|', limit = 4)
                        if (seg.size == 4) {
                            val k = seg[1].toIntOrNull() ?: return true
                            want = seg[2].toIntOrNull() ?: want
                            parts[k] = seg[3]
                            if (want > 0 && parts.size >= want) {
                                finish((1..want).mapNotNull { parts[it] }.joinToString(""), "拿到响应体")
                            }
                        }
                        return true
                    }
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        finish(null, "renderer 崩了")
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        pages++
                        YLog.i("douyin", "搜索页开始：$url")
                        // 搜索请求在页面脚本跑起来几十毫秒内就发了，hook 必须早注入
                        main.postDelayed({
                            view.evaluateJavascript(
                                com.yanchi.music.core.webview.DouyinHook.SEARCH,
                            ) { r -> YLog.i("douyin", "搜索 hook -> ${(r ?: "").take(24)}") }
                        }, 600)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val u = request.url.toString()
                        if (u.contains("/general/search") || u.contains("/search/item")) {
                            // 把这条真实请求的**参数表**记进日志：搜索签名能不能像 comment 那样复用，
                            // 就取决于这份表（换 keyword 要不要重签，一眼能看出来）。
                            // 只打参数名和签名长度，不把 a_bogus 原值落盘。
                            val keys = runCatching {
                                request.url.queryParameterNames.toList()
                            }.getOrDefault(emptyList())
                            val bogus = request.url.getQueryParameter("a_bogus")?.length ?: 0
                            val ms = request.url.getQueryParameter("msToken")?.length ?: 0
                            val kw = (request.url.getQueryParameter("keyword") ?: "").take(16)
                            YLog.i(
                                "douyin",
                                "搜索真实请求 ${u.substringBefore("?")}｜${keys.size} 参｜" +
                                    "keyword=$kw｜a_bogus=$bogus｜msToken=$ms｜${keys.joinToString(",")}",
                            )
                        }
                        return null
                    }

                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "搜索页加载失败 $code $desc")
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("www.douyin.com")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl(pageUrl)

                main.post(object : Runnable {
                    override fun run() {
                        val self = this
                        if (done) return
                        if (ticks++ > (waitMs / 1200)) {
                            finish(null, "超时：页面没发出 search 请求")
                            return
                        }
                        web.evaluateJavascript("(window.__yt_search||[]).length") { r ->
                            val n = runCatching { r?.trim('"')?.toIntOrNull() ?: 0 }.getOrDefault(0)
                            if (n > 0 && ticks - lastSend >= 3) {
                                lastSend = ticks
                                send()
                            }
                        }
                        main.postDelayed(self, 1200)
                    }
                }.also { main.postDelayed(it, 1200) })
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

    // ------------------------------------------------------------------
    // 通用「借页面身份」：via = web
    //
    // 有一类站点，纯 HTTP 无论怎么复刻签名都过不去：它要的不是某个参数，而是**这台浏览器本身**
    // —— _uuid / b_lsid / buvid_fp / xm-sign 这类由页面 JS 现算、还绑 navigator/canvas 的东西。
    // 复刻它们等于自研浏览器指纹，根本没有维护底。
    //
    // 已验证的路子（抖音从 0.18.15 起就这么跑）：**让页面自己发那条请求，我们只借它的上下文**。
    // 页面里的 fetch 天然带齐 cookie / referer / UA 和它自己算的签名，body 和浏览器里一模一样。
    // 这里把它抽成通用能力，声明式配置用 `"via": { "web": ... }` 点名。
    //
    // 实测（2026-12-26，宿主机真 Chrome，不是推断）：
    //  - 喜马拉雅搜索：页面发的 revision/search 参数里**没有** xm-sign，页内 fetch 复放回
    //    200 / 12,161 字节 / data.track.docs 15 条；
    //  - B 站空间：页面自己发的那条 wbi/acc/info 也是 **-352 风控**，cookie 里 buvid3/buvid4/
    //    buvid_fp/bili_ticket 全齐 —— 说明是本机出口 IP 被标记，不是缺能力。
    //    这种情况报错要如实说「环境」，别让人去改配置。
    // ------------------------------------------------------------------

    /** 同一页面同一条匹配在 3 分钟内复用：搜索页是个 SPA，别为同一个词反复开页面 */
    private const val GRAB_TTL_MS = 3 * 60 * 1000L
    private val grabs = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * 在 [pageUrl] 的上下文里把一条请求复放一次，拿它的响应体。
     *
     * @param match 页面自己发出的 URL 片段（如 `revision/search`、`/aweme/post/`）
     * @param waitMs 等页面发出这条请求的上限；拿到之后还要再等 fetch 回来，所以总超时会多 25 秒
     * @param cookieHost 需要哪一份登录态（如 `www.ximalaya.com`），null 表示不灌
     * @param clickJs 页面完成后再补一次点击（有些接口点了才发）
     * @return 响应体；拿不到返回 null（超时 / renderer 崩 / fetch 报错），由调用方如实报失败
     */
    suspend fun grab(
        pageUrl: String,
        match: String,
        waitMs: Long = 20_000,
        cookieHost: String? = null,
        mobileUa: Boolean = true,
        clickJs: String? = null,
        force: Boolean = false,
    ): String? = withContext(Dispatchers.Main) {
        val key = "$pageUrl|$match"
        if (!force) grabs[key]?.let { (body, at) ->
            if (System.currentTimeMillis() - at < GRAB_TTL_MS) {
                YLog.i("web", "grab 复用 ${(System.currentTimeMillis() - at) / 1000}s 前的结果（$match）")
                return@withContext body
            }
        }
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(waitMs + 25_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, if (mobileUa) UA_ANDROID else UA_DESKTOP)
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var hit: String? = null
                var fetched = false
                var fetchAt = 0
                var ticks = 0
                var pages = 0
                val t0 = System.currentTimeMillis()
                val parts = LinkedHashMap<Int, String>()
                var want = 0
                fun finish(v: String?, why: String) {
                    if (done) return
                    done = true
                    YLog.i(
                        "web",
                        "grab 结束（$why）：${v?.length ?: 0} 字节，${System.currentTimeMillis() - t0}ms",
                    )
                    if (v != null) grabs[key] = v to System.currentTimeMillis()
                    if (cont.isActive) cont.resume(v)
                    cleanup(web)
                }
                // 长 body 走 console 分片：evaluateJavascript 的返回值在几十 KB 上会回 null
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        val s = m.message() ?: return true
                        if (!s.startsWith("VG|")) return true
                        val seg = s.split('|', limit = 4)
                        if (seg.size == 4) {
                            val k = seg[1].toIntOrNull() ?: return true
                            want = seg[2].toIntOrNull() ?: want
                            parts[k] = seg[3]
                            if (want > 0 && parts.size >= want) {
                                finish((1..want).mapNotNull { parts[it] }.joinToString(""), "拿到 body")
                            }
                        }
                        return true
                    }
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        finish(null, "renderer 崩了 didCrash=${detail.didCrash()}")
                        return true
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val u = request.url.toString()
                        if (hit == null && u.contains(match)) {
                            hit = u
                            YLog.i(
                                "web",
                                "截到页面请求 ${u.substringBefore('?')}（+${System.currentTimeMillis() - t0}ms）",
                            )
                        }
                        return null
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        pages++
                        YLog.i("web", "打开 $url")
                    }

                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("web", "页面错误 $code $desc")
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (clickJs == null) return
                        main.postDelayed({
                            view.evaluateJavascript(clickJs) { r ->
                                YLog.i("web", "补点击 -> ${(r ?: "null").take(40)}")
                            }
                        }, 2500)
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                cookieHost?.let { injectCookies(it) }
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl(pageUrl)

                main.post(object : Runnable {
                    override fun run() {
                        if (done) return
                        if (ticks++ > (waitMs / 500 + 50)) {
                            finish(
                                null,
                                "超时：${if (hit == null) "页面没发过含「$match」的请求" else "页内 fetch 没回 body"}",
                            )
                            return
                        }
                        val h = hit
                        if (h == null) {
                            main.postDelayed(this, 500)
                            return
                        }
                        if (!fetched) {
                            fetched = true
                            fetchAt = ticks
                            // 只在页面上下文里 fetch：cookie、referer、UA 都是它自己的
                            val js = "(function(){window.__vg='';fetch(" +
                                org.json.JSONObject.quote(h) +
                                ",{credentials:'include'}).then(function(r){return r.text()})" +
                                ".then(function(t){window.__vg=t})" +
                                ".catch(function(e){window.__vg='ERR:'+e});return 'go';})()"
                            web.evaluateJavascript(js) { r ->
                                YLog.i("web", "页内 fetch 注入 -> ${(r ?: "").take(16)}")
                            }
                            main.postDelayed(this, 700)
                            return
                        }
                        // 每 3 秒重发一次分片（parts 按序号覆盖，幂等）：丢一片不至于整趟白等
                        if ((ticks - fetchAt) % 6 == 1) {
                            web.evaluateJavascript(
                                "(function(){var t=window.__vg||'';if(!t)return '0';" +
                                    "if(t.slice(0,3)==='ERR')return t;" +
                                    "var n=Math.ceil(t.length/400);" +
                                    "for(var k=0;k<n;k++){console.log('VG|'+(k+1)+'|'+n+'|'+t.slice(k*400,(k+1)*400));}" +
                                    "return String(n);})()",
                            ) { r ->
                                val v = (r ?: "").trim('"')
                                if (v.startsWith("ERR")) finish(null, "页内 fetch 失败：$v")
                                else YLog.i("web", "回传 $v 片")
                            }
                        }
                        main.postDelayed(this, 500)
                    }
                }.also { main.postDelayed(it, 800) })
            }
        }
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
