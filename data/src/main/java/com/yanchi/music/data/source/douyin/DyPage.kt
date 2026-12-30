package com.yanchi.music.data.source.douyin

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.WebViewInfo
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import kotlin.coroutines.resume

/**
 * 抖音「签名 URL 截取 + 原生复放」，给需要页面上下文的接口用（评论、某人主页、某条作品）。
 *
 * 抖音 web 每条接口要 `a_bogus`（214 字符，随 query 算，在页面自己的 webmssdk 里），Kotlin 侧不复刻；
 * 但页面发出的那条 URL 可以被 OkHttp 原样复放（同 cookie / UA / Referer），只绑 path 与部分参数，
 * `cursor` / `count` 改了照样过。
 *
 * 实测：`comment/list` → 200 / total=10196 / 5 条，改成 `cursor=5&count=20` 仍 200 / 20 条；
 * `aweme/post` → 21 条 / has_more=1；`user/profile/other` → 粉丝 7,921,542。
 * 无签名对照：`tab/feed`、`hot/search/list` 有数据（只需 cookie）；`comment/list` 200 + **0 字节**；
 * `aweme/detail` **403 `Uifid Not Found`** —— 挡的是缺身份（UIFID），不是缺 a_bogus，现签仍必需。
 *
 * 走的顺序（[signed]）：常驻签名页（[DyWarm]）优先，冷路径新建 WebView 兜底。
 */
internal object DyPage {

    /**
     * 截获轮询间隔。250ms 是一次 webmssdk 请求的正常最短回声，再密就是空转，
     * 主线程 post 也会开始抢渲染线程的活。
     */
    private const val POLL_MS = 250L

    /**
     * 催请求的滚动：滚 window，同时滚页内「最高的那个可滚动容器」。
     * 抖音投稿列表是虚拟滚动，容器不一定是 window —— 只滚 window 时页面动了、列表不加载，请求一条都不发。
     */
    private const val NUDGE_JS = """(function(){
      try{
        var best=null,bh=0,els=document.querySelectorAll('div');
        for(var i=0;i<els.length;i++){var e=els[i];
          if(e.scrollHeight>e.clientHeight+80&&e.clientHeight>200&&e.scrollHeight>bh){bh=e.scrollHeight;best=e;}}
        window.scrollTo(0,document.body.scrollHeight);
        if(best){best.scrollTop=best.scrollHeight;}
        return (best?best.scrollTop:-1)+'/'+document.body.scrollHeight+'/'+bh;
      }catch(e){return 'ERR:'+e}
    })()"""

    /** 超时前把页面特征打出来，下次一眼定性：SSR 内嵌 / 验证墙 / 页面正常但接口不触发 */
    private const val PAGE_DUMP_JS = """(function(){
      try{
        var h=document.documentElement.outerHTML;
        return [h.length,
          h.indexOf('aweme_list')>=0?1:0,
          h.indexOf('_ROUTER_DATA')>=0?1:0,
          h.indexOf('RENDER_DATA')>=0?1:0,
          h.indexOf('captcha')>=0?1:0,
          (document.title||'').slice(0,30),
          ((window.__ytClickLog||[]).slice(-6).join(',')||'-')
        ].join('|');
      }catch(e){return 'ERR:'+e}
    })()"""

    /**
     * @param matches URL 片段（如 `comment/list`），页面发出的请求命中任意一条就算
     * @param clickJs 页面加载完后补的一次 JS 点击（评论要人点一下才请求）
     * @param ua 传 null = 用 WebView 内核的真实 UA（**抖音必须如此**：伪造的 UA 与
     *   navigator.platform 矛盾时 acrawler 判定环境不一致，页面只给首页壳，不发 comment/list）
     * @return (签名 URL, 响应体, 方法)；拿不到返回 null
     */
    suspend fun signed(
        pageUrl: String,
        matches: List<String>,
        waitMs: Long = 30_000,
        clickJs: String? = null,
        ua: String? = null,
        /**
         * 走「Linux 桌面 UA 的冷页面」，**不碰常驻页**。
         *
         * 给评论/回复这条链用：真机 WebView 的真实 UA 是移动的，抖音会 302 到 `m.douyin.com/share/video`，
         * 那页纯 SSR、一条接口都不发（还自己拉 `snssdk1128://` 把页面砸成错误页）。
         */
        desktop: Boolean = false,
        /** 常驻页那轮把页面加载完成了几次（0 = 页面压根没加载完，才值得再开一次冷路径） */
        loadedOnce: (Boolean) -> Unit = {},
    ): Triple<String, String, String>? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext

        // 让位中（登录页/退出清理/Hook）一律不建页：任何抖音页都会往同一个 localStorage 写
        // s_v_web_id / msToken 这类设备标识，登录期间再开一个就等于让登录页带着别人的身份去登。
        if (DyWarm.isHeld()) {
            YLog.w("douyin", "抖音让位中，这次不现签也不建页（$pageUrl）")
            return@withContext null
        }

        // 内核门槛：系统 WebView 太旧时 webmssdk 连全局都挂不上，开页只是白等 30 秒，直接不跑
        if (WebViewInfo.tooOld(ctx)) {
            YLog.w("douyin", "系统 WebView 内核 ${WebViewInfo.short(ctx)} 低于 ${WebViewInfo.MIN_MAJOR}，这次不跑现签")
            return@withContext null
        }

        // ⓪ 桌面 UA 冷页面（评论/回复专用）：不排队、不用常驻页
        if (desktop) {
            YLog.i("douyin", "桌面 UA 开页（${pageUrl}）—— 移动 UA 会被 302 到 m 分享页，那页不发任何接口")
            val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_DESKTOP_LINUX)
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            HiddenShell.attach(box, web)
            return@withContext grab(
                web, pageUrl, matches, waitMs, clickJs,
                destroyOnFinish = true, putPool = false,
            )
        }

        // ① 常驻签名页：能用就用，省掉建页 + webmssdk 首次初始化（3–8s）。
        // 抢不到先排队等最多 8 秒，不要一抢不到就新建 WebView：视频流几条同时要签名时，
        // 几个页面各自 loadUrl 互相打断，现签会成批超时。
        val locked = kotlinx.coroutines.withTimeoutOrNull(8_000) { DyWarm.mutex.lock() }
        if (locked != null) {
            try {
                // 不让调用方指定 UA：常驻页必须和登录页同一套身份（DyWarm 自己读 UaPrefs/FpPrefs）
                val warm = runCatching { DyWarm.ensure(ctx) }.getOrNull()
                if (warm != null) {
                    var pagesSeen = 0
                    val got = grab(
                        warm, pageUrl, matches, waitMs, clickJs,
                        destroyOnFinish = false,
                        onPages = { pagesSeen = it },
                    )
                    if (got != null) return@withContext got
                    // 常驻页这轮没抓到：页面状态可能坏了（被导航走、登录态失效），销毁它下次重建。
                    // 但**页面已经加载完成过**就别再开冷路径 —— 同址同 cookie，结果一样，只把等待翻倍。
                    loadedOnce(pagesSeen > 0)
                    YLog.w("douyin", "常驻签名页这轮没抓成（页面完成 $pagesSeen 次），销毁后走冷路径")
                    DyWarm.drop()
                    if (pagesSeen > 0) {
                        YLog.w(
                            "douyin",
                            "这页已经加载完成过还是没发出请求 —— 同一页面再开一次也是同样结果，" +
                                "这次不再开冷路径（省一轮 ${waitMs}ms）",
                        )
                        return@withContext null
                    }
                }
            } finally {
                DyWarm.mutex.unlock()
            }
        } else {
            YLog.w("douyin", "常驻签名页排队 8 秒没轮到（前一个任务卡着），这次走冷路径")
        }

        // ② 冷路径：新建一个 WebView
        val web = HiddenShell.makeWeb(ctx, ua)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        HiddenShell.attach(box, web)
        grab(web, pageUrl, matches, waitMs, clickJs, destroyOnFinish = true)
    }

    /**
     * 在一个已经存在的 WebView 上把签名 URL 抓出来。
     *
     * @param destroyOnFinish 收工时是否销毁这个 WebView。常驻页传 false —— 抓完只换回空闲 client。
     */
    private suspend fun grab(
        web: WebView,
        pageUrl: String,
        matches: List<String>,
        waitMs: Long,
        clickJs: String?,
        destroyOnFinish: Boolean,
        /**
         * 抓到的签名要不要进全局签名池。
         * 桌面 UA 截到的签名不能进池：池里的 [DySignPool.anySign] 会被评论「借签」拿去用移动 UA 复放，
         * 同一份 a_bogus 换 UA 就是 0 字节。
         */
        putPool: Boolean = true,
        onPages: (Int) -> Unit = {},
    ): Triple<String, String, String>? = withTimeoutOrNull(waitMs + 30_000) {
        suspendCancellableCoroutine<Triple<String, String, String>?> { cont ->
            val grabbed = Collections.synchronizedList(ArrayList<String>())
            // 每条请求的方法：feed 是 POST，其余 GET —— 复放时必须按原方法发，否则 404
            val methods = Collections.synchronizedMap(HashMap<String, String>())
            // 页面原请求的 Referer：复放时照抄。实测 user/profile/other 用首页 Referer 复放
            // 会回 status_code=2，用页面自己那条才算原样上下文
            val referers = Collections.synchronizedMap(HashMap<String, String>())
            val tried = HashSet<String>()
            var done = false
            var pages = 0
            /** 深链拦截只记一次日志，别每条导航刷屏 */
            var nonHttpLogged = false
            val t0 = System.currentTimeMillis()

            fun finish(v: Triple<String, String, String>?) {
                if (done) return
                done = true
                onPages(pages)
                YLog.i(
                    "douyin",
                    "现签结束：${v?.second?.length ?: 0} 字节，耗时 ${System.currentTimeMillis() - t0}ms" +
                        "（页面完成 $pages 次${if (destroyOnFinish) "" else "，常驻页保留"}）",
                )
                if (cont.isActive) cont.resume(v)
                if (destroyOnFinish) HiddenShell.cleanup(web)
            }

            // 催请求滚动：页面完成（或复用页就绪）后每 1.2s 滚一次，最多 8 次 ≈ 10 秒。
            // 一个 Runnable 只跑一条，done 后自然停。
            var nudges = 0
            var nudging = false
            fun startNudge(view: WebView) {
                if (nudging || done) return
                nudging = true
                HiddenShell.main.post(object : Runnable {
                    override fun run() {
                        if (done || nudges >= 8) return
                        nudges++
                        view.evaluateJavascript(NUDGE_JS) { r ->
                            YLog.i("douyin", "催请求第 $nudges 次滚到底 -> ${(r ?: "null").take(24)}")
                        }
                        HiddenShell.main.postDelayed(this, 1_200)
                    }
                })
            }

            /**
             * 超时的时候把「页面到底是什么样」记下来再收工：
             * 页面内嵌了数据 / 被验证墙拦住 / 页面正常但接口不触发，这三种下一轮该做的事完全不同。
             */
            fun dumpPage(view: WebView, then: () -> Unit) {
                var settled = false
                fun once() {
                    if (settled) return
                    settled = true
                    then()
                }
                HiddenShell.main.postDelayed(Runnable { once() }, 1_500)
                view.evaluateJavascript(PAGE_DUMP_JS) { r ->
                    YLog.i("douyin", "页面特征：${(r ?: "null").take(120)}")
                    once()
                }
            }

            HiddenShell.injectCookies("www.douyin.com")

            // 页面自己发出的请求，URL 里已经带齐 a_bogus/msToken/verifyFp
            web.webViewClient = object : WebViewClient() {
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

                /**
                 * 拦掉页面自己发起的 App 深链（`snssdk1128://aweme/detail/…`）。
                 *
                 * 不拦的话：Android WebView 处理不了未知 scheme → `ERR_UNKNOWN_URL_SCHEME`，
                 * 当前文档被换成「网页无法打开」，之后 acrawler 挂不上、任何接口都不再发。
                 * 返回 true 只是取消这次导航，页面本身留着。
                 */
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    val scheme = request.url.scheme.orEmpty()
                    if (scheme == "http" || scheme == "https" || scheme.isBlank()) return false
                    if (!nonHttpLogged) {
                        nonHttpLogged = true
                        YLog.w("douyin", "拦下页面自动拉起的深链 $scheme://（不拦就会把页面砸成「网页无法打开」）")
                    }
                    return true
                }

                override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                    YLog.w("douyin", "加载失败 $code $desc")
                }

                override fun onPageFinished(view: WebView, url: String) {
                    YLog.i("douyin", "页面完成 $url（第 $pages 次）标题=${view.title?.take(40)}")
                    // 靠「滚到底」才发请求的页面（作者主页投稿、搜索下一页）没有可点的地方，
                    // 所以页面完成后统一起一个催请求滚动定时器，冷热路径都覆盖。
                    // 只在 clickJs 为空时滚：评论面板是 toggle，页面主体一滚可能把它关掉。
                    if (clickJs == null) startNudge(view)
                    // 自检签名 SDK：这一页加载完，签名要么已算好要么永远不会算了，是「现签行不行」的现场证据。
                    // 缓 1.5s 再查：首页引导脚本要等 JSVMP 字节码慢热完才把 frontierSign 挂上，当场查是假阴性。
                    CoroutineScope(Dispatchers.Main).launch {
                        delay(1_500)
                        DySelfCheck.check(view, "现签")
                    }
                    // 补点击：传进来的 JS 本身就是「每 1500ms 点一次、连点 9 次」的循环，
                    // 装得越早覆盖窗口越完整，所以 onPageFinished 当场装。
                    // 不能再补装第二次：两段 interval 会同时点，toggle 反复开合反而可能一直不发请求。
                    if (clickJs != null) {
                        view.evaluateJavascript(clickJs) { r ->
                            YLog.i("douyin", "补点击 -> ${(r ?: "null").take(60)}")
                        }
                    }
                }
            }

            cont.invokeOnCancellation { if (destroyOnFinish) HiddenShell.cleanup(web) }

            // 常驻页可能已经停在这个地址上：有 clickJs 就补点击，同时一律先滚一下催它发请求
            // （作者主页投稿是滚到底才发的，没有可点的地方；复用页也不会触发 onPageFinished）。
            val reusedPage = pageUrl.isNotBlank() && web.url == pageUrl
            if (reusedPage) {
                YLog.i("douyin", "常驻页已经在这个页面，先滚一下催请求")
                web.evaluateJavascript(NUDGE_JS) { h ->
                    YLog.i("douyin", "滚到底(复用页) -> ${(h ?: "null").take(24)}")
                }
                // 复用页不会触发 onPageFinished，滚动定时器得在这里自己起
                if (clickJs == null) startNudge(web)
                if (clickJs != null) {
                    web.evaluateJavascript(clickJs) { r ->
                        YLog.i("douyin", "补点击(复用页) -> ${(r ?: "null").take(60)}")
                    }
                }
            } else if (pageUrl.isNotBlank()) {
                web.loadUrl(pageUrl)
            }
            var reloaded = false

            val ua = web.settings.userAgentString
            val ck = HiddenShell.cookieOf("www.douyin.com")
            YLog.i("douyin", "页面就绪，等它自己发 ${matches.joinToString("/")}（cookie ${ck.length} 字符）")

            // 每 250ms 试一次：抓到的新 URL 逐条复放，谁先给出像样的 JSON 就用谁
            HiddenShell.main.postDelayed(object : Runnable {
                private var ticks = 0
                private var busy = false
                private var fails = 0
                override fun run() {
                    if (done) return
                    if (ticks++ > (waitMs / POLL_MS)) {
                        YLog.w(
                            "douyin",
                            "超时：等满 ${waitMs}ms 没截到 ${matches.joinToString("/")}" +
                                "（催请求滚动 $nudges 次，页面完成 $pages 次）",
                        )
                        dumpPage(web) { finish(null) }
                        return
                    }
                    val pending = synchronized(grabbed) { grabbed.toList() }.filter { it !in tried }
                    if (pending.isEmpty() || busy) {
                        // 复用页滚过还是啥都没发：8 秒时强制重载一次（页面状态坏了只有重载能救），
                        // 别把剩下 7 秒白等完再报超时。
                        if (reusedPage && !reloaded && ticks > (8_000 / POLL_MS) && synchronized(grabbed) { grabbed.isEmpty() }) {
                            reloaded = true
                            YLog.w("douyin", "复用页 8 秒没发出任何请求，强制重载一次")
                            web.loadUrl(pageUrl)
                        }
                        HiddenShell.main.postDelayed(this, POLL_MS)
                        return
                    }
                    val u = pending.first()
                    tried.add(u)
                    busy = true
                    YLog.i("douyin", "截到请求，复放：${u.substringAfter("?").take(60)}")
                    CoroutineScope(Dispatchers.IO).launch {
                        val m = methods[u] ?: "GET"
                        val body = DySignPool.replay(
                            url = u,
                            method = m,
                            ua = ua,
                            cookie = ck,
                            referer = referers[u] ?: "https://www.douyin.com/",
                        )
                        busy = false
                        if (DySignPool.ok(body)) {
                            val good = body.orEmpty()
                            YLog.i("douyin", "复放成功 ${good.length} 字节（$m）")
                            // 存进签名池：同 path 之后 30 分钟内零开页复用
                            if (putPool) DySignPool.put(matches.first(), u, m)
                            finish(Triple(u, good, m))
                        } else {
                            fails++
                            // 连续几条都复放不出数据，多半是风控或登录态失效：别硬等满 waitMs
                            if (fails >= 3) {
                                YLog.w("douyin", "连续 $fails 条复放都没数据，提前结束（不等满 ${waitMs}ms）")
                                // 也 dump：有请求但复放不出 vs 一条请求都没有，是两码事，现场必须一起留下。
                                dumpPage(web) { finish(null) }
                            } else {
                                YLog.w("douyin", "这条复放没数据（${body?.length ?: -1} 字节），第 $fails 次，换下一条")
                            }
                        }
                    }
                }
            }, POLL_MS)
        }
    }
}
