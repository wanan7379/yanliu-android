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
 * 为什么这么做：抖音 web 的每条接口要 `a_bogus`（214 字符，随 query 算，在页面自己的 webmssdk 里），
 * Kotlin 侧不复刻也不调它的内部函数。但 **页面自己发出的那条 URL 可以被 OkHttp 原样复放**
 * （同 cookie、同 UA、同 Referer），而且它只绑 path 和部分参数，`cursor` / `count` 改了照样过。
 *
 * 实测（宿主机 curl 复放）：
 *  - `aweme/v1/web/comment/list`（cursor=0/count=5）→ 200 / 31,963B / total=10196 / 5 条；
 *  - 把 `cursor=5&count=20` 改掉 → 仍 200 / status=0 / 20 条，首条正好是第 6 条；
 *  - `aweme/v1/web/aweme/post` → 200 / 2,121,734B / 21 条 / has_more=1；
 *  - `aweme/v1/web/user/profile/other` → 200 / 13,121B / 粉丝 7,921,542。
 *
 * 2026-12-28 用宿主机 Chromium（x86_64，与 App 内系统 WebView 同引擎）复核「能不能不做签名」：
 *  - `tab/feed` 无签名 → 200 / 229,724B，`aweme_list` 有数据（**feed 不需要签名**）；
 *  - `hot/search/list` 无签名 → 200 / 66,386B 有数据（只需要 cookie）；
 *  - `comment/list` 用真实 aweme_id 无签名 → 200 / **0 字节**（软拒）；
 *  - `aweme/detail` 用真实 aweme_id 无签名 → **403 `Blocked by ArgusSecurityPlugin Uifid Not Found`**。
 * → 评论/详情挡的不是「缺 a_bogus」，是「缺身份（UIFID）」。所以现签仍然必需。
 *
 * 走的顺序（[signed]）：
 *  1. 常驻签名页（[DyWarm]）：页面/引擎都已就绪，只补一次 `loadUrl`；
 *  2. 冷路径：新建 WebView（常驻页被占/坏掉时）。
 */
internal object DyPage {

    /**
     * 截获轮询间隔。原来是 700ms —— 抓到的 URL 平均要等半拍才被复放，
     * 一次现签白搭 350ms 左右。250ms 是一次 webmssdk 请求的正常最短回声，
     * 再密就是空转（主线程 post 也会开始抢渲染线程的活）。
     */
    private const val POLL_MS = 250L

    /**
     * 催请求的滚动：滚窗口，同时滚页内「最高的那个可滚动容器」。
     * 抖音的投稿列表是虚拟滚动，滚动容器不一定是 window —— 只滚 window 时
     * 页面看起来动了、列表却没往上加载，请求一条都不发。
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
     *   navigator.platform 自相矛盾时，acrawler 会判定环境不一致，页面只给一个首页壳，
     *   既不渲染评论区也不发 comment/list —— 这是 2026-12-28 宿主机同 URL 对照实测的结论）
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
         * 常驻页的 UA 是真实 UA（feed 那条链依赖它），所以这里只能自己新建一个桌面 UA 的页面。
         */
        desktop: Boolean = false,
        /** 常驻页那轮把页面加载完成了几次（0 = 页面压根没加载完，才值得再开一次冷路径） */
        loadedOnce: (Boolean) -> Unit = {},
    ): Triple<String, String, String>? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext

        // 内核门槛：系统 WebView 太旧时 webmssdk 连全局都挂不上，开页只是白等 30 秒，
        // 用户看到的是「转圈然后什么都没有」。这里直接不跑，日志里写明原因。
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

        // ① 常驻签名页：能用就用，省掉建页 + webmssdk 首次初始化（3–8s）
        // 抢不到常驻页先**排队等**（最多 8 秒），不要一抢不到就自己新建 WebView：
        // 0.24.9 前的真机日志里，视频流几条同时要签名，抢不到的全走冷路径，几个页面
        // 各自 loadUrl 互相打断，6 次现签 5 次「页面没发出 comment/list」超时。
        // 排队 8 秒仍轮不到（前一个任务确实卡着），才走冷路径兜底。
        val locked = kotlinx.coroutines.withTimeoutOrNull(8_000) { DyWarm.mutex.lock() }
        if (locked != null) {
            try {
                val warm = runCatching { DyWarm.ensure(ctx, ua) }.getOrNull()
                if (warm != null) {
                    var pagesSeen = 0
                    val got = grab(
                        warm, pageUrl, matches, waitMs, clickJs,
                        destroyOnFinish = false,
                        onPages = { pagesSeen = it },
                    )
                    if (got != null) return@withContext got
                    // 常驻页这轮没抓到：可能是页面状态坏了（被导航走、登录态失效），
                    // 销毁它，下次重建 —— 不要带着坏状态继续用。
                    //
                    // 但**页面如果已经加载完成过**，就别再开冷路径了：同一个地址、同一份 cookie，
                    // 再开一次也是同样的结果，只是把等待时间翻倍。
                    // 真机日志（2026-12-28 18:36）就是这样：常驻页 15.4 秒 0 请求 → 销毁 →
                    // 冷路径又 loadUrl 同一个视频页又来一遍，用户看到的是「转圈三十秒」。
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
         * 同一份 a_bogus 换 UA 就是 0 字节，等于把借签那条路毒掉 10 分钟。
         */
        putPool: Boolean = true,
        onPages: (Int) -> Unit = {},
    ): Triple<String, String, String>? = withTimeoutOrNull(waitMs + 30_000) {
        suspendCancellableCoroutine<Triple<String, String, String>?> { cont ->
            val grabbed = Collections.synchronizedList(ArrayList<String>())
            // 每条请求的方法：feed 是 POST，其余 GET —— 复放时必须按原方法发，否则 404
            val methods = Collections.synchronizedMap(HashMap<String, String>())
            // 页面原请求的 Referer：复放时照抄。实测 user/profile/other 用首页 Referer 复放
            // 会回 status_code=2，用页面自己的 URL 当 Referer 才是原样的请求上下文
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
             * 超时的时候，把「页面到底是什么样」记下来再收工。
             * 之前超时只写一句「页面没发出请求」，看不出是页面内嵌了数据、还是被验证墙拦住
             * 停在别的页面上 —— 这两种下一轮该做的事完全不同，必须现场留证据。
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
                 * 拦掉页面自己发起的 App 深链。
                 *
                 * 真机日志（2026-12-28 20:51）：`m.douyin.com/share/video/…` 加载完立刻跳
                 * `snssdk1128://aweme/detail/…`（`launch_h5_method=…_video_auto_open`，是页面自动拉起的），
                 * Android WebView 处理不了未知 scheme → `onReceivedError -10 ERR_UNKNOWN_URL_SCHEME`
                 * → 当前文档被换成「网页无法打开」（`outerHTML` 只剩 2652 字节、`chrome-error://chromewebdata`），
                 * 之后 acrawler 挂不上、任何接口都不会再发。返回 true 只是取消这次导航，页面本身留着。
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
                    // 靠「滚到底」才发请求的页面（作者主页的投稿、搜索的下一页）没有可点的地方，
                    // 0.24.8 之前只在「复用页」分支滚过一次，冷路径 loadUrl 之后一动不动 ——
                    // 真机现场就是「15 秒一条 aweme/post 都没有，界面一直转圈」。
                    // 这里改成：页面完成后统一起一个催请求的滚动定时器，冷热路径都覆盖。
                    // 只在 clickJs 为空时滚：评论面板是 toggle，页面主体一滚面板可能被关掉，
                    // 那种场景靠 clickJs 循环点按钮，不能混着滚。
                    if (clickJs == null) startNudge(view)
                    // 自检签名 SDK：这一页已经加载完，签名要么已算好要么永远不会算了，
                    // 此刻的结果就是「这次现签为什么行/不行」的现场证据。
                    // 缓 1.5s 再查：首页末尾那段引导脚本要等 JSVMP 字节码慢热完才把 frontierSign 挂上，
                    // onPageFinished 当场查会拿到「成员齐了但实算失败」的假阴性。
                    CoroutineScope(Dispatchers.Main).launch {
                        delay(1_500)
                        DySelfCheck.check(view, "现签")
                    }
                    // 补点击：以前固定死等 2500ms 才装，等于每次评论白花 2.5 秒。
                    // 而传进来的那段 JS 本身就是「每 1500ms 点一次、连点 9 次」的循环，
                    // 装得越早覆盖窗口越完整 —— 所以 onPageFinished 当场就装，不等。
                    // 不能再补装第二次：两段 interval 会同时点，评论面板是 toggle，
                    // 反复开合反而可能一直不发请求。
                    if (clickJs != null) {
                        view.evaluateJavascript(clickJs) { r ->
                            YLog.i("douyin", "补点击 -> ${(r ?: "null").take(60)}")
                        }
                    }
                }
            }

            cont.invokeOnCancellation { if (destroyOnFinish) HiddenShell.cleanup(web) }

            // 常驻页可能已经停在这个地址上。以前这里一律「不重载，直接补点击」——但作者主页的
            // 投稿是**滚到底**才发出的，根本没有可点的地方（clickJs 为空），于是页面静止、
            // 15 秒一条 aweme/post 都没有，界面就一直转圈（0.24.8 前的真实现场）。
            // 现在：有 clickJs 才补点击，同时一律先滚一下催它发请求。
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
                            // 页面发了好几条都复放不出数据，通常是被风控或登录态失效：
                            // 别硬等满 waitMs（以前默认 70s，白等一轮）
                            if (fails >= 3) {
                                YLog.w("douyin", "连续 $fails 条复放都没数据，提前结束（不等满 ${waitMs}ms）")
                                // 这里也 dump：有请求但一条都复放不出，和「一条请求都没有」
                                // 是两码事（前者多半是风控/登录态，后者多半是页面没触发），
                                // 下一轮该改哪里完全不同，必须把页面现场一起留下。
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
