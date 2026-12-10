package com.yanchi.music.core.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
     */
    suspend fun douyinFeedJson(count: Int = 20): String? = withContext(Dispatchers.Main) {
        val box = host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(70_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = makeWeb(ctx, UA_DESKTOP)
                var done = false
                goneHook = {
                    if (!done && cont.isActive) { done = true; cont.resume(null) }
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

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        YLog.i("douyin", "打开 $url")
                    }
                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "加载失败 $code $desc $failingUrl")
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (done) return
                        YLog.i("douyin", "页面完成 $url，5s 后注入 fetch")
                        main.postDelayed({
                            val js = """
                                window.__yt_feed = null;
                                fetch('/aweme/v1/web/tab/feed/?device_platform=webapp&aid=6383&channel=channel_pc_web' +
                                      '&pc_client_type=1&version_code=170400&version_name=17.4.0&cookie_enabled=true' +
                                      '&screen_width=1100&screen_height=800&browser_language=zh-CN&browser_platform=Win32' +
                                      '&browser_name=Chrome&browser_version=134.0.0.0&count=$count&fresh_type=4',
                                      {credentials:'include'})
                                  .then(function(r){ return r.text(); })
                                  .then(function(t){
                                      if (!t || t.length < 200) { window.__yt_feed = 'ERR:short ' + t; return; }
                                      window.__yt_feed = t;
                                  })
                                  .catch(function(e){ window.__yt_feed = 'ERR:' + e; });
                                'started';
                            """.trimIndent()
                            view.evaluateJavascript(js) { r -> YLog.i("douyin", "注入结果 $r") }
                        }, 5000)
                    }
                }
                cont.invokeOnCancellation { cleanup(web) }
                injectCookies("www.douyin.com")
                box.addView(web, FrameLayout.LayoutParams(1080, 1920))
                web.loadUrl("https://www.douyin.com/?recommend=1")

                // 轮询全局变量，拿到就回传（evaluateJavascript 本身不支持 Promise 回调）
                main.post(object : Runnable {
                    private var ticks = 0
                    override fun run() {
                        if (done) return
                        if (ticks++ > 50) {
                            done = true
                            if (cont.isActive) cont.resume(null)
                            cleanup(web)
                            return
                        }
                        web.evaluateJavascript("window.__yt_feed||''") { raw ->
                            val s = runCatching {
                                org.json.JSONTokener(raw ?: "null").nextValue() as? String
                            }.getOrNull()
                            if (!s.isNullOrBlank() && s.startsWith("ERR:")) {
                                if (ticks % 10 == 0) YLog.w("douyin", "fetch 失败: ${s.take(120)}")
                            } else if (!s.isNullOrBlank() && s != "null" && s.length > 2000) {
                                done = true
                                YLog.i("douyin", "feed 拿到 ${s.length} 字节")
                                if (cont.isActive) cont.resume(s)
                                cleanup(web)
                            }
                        }
                        if (!done) main.postDelayed(this, 800)
                        else goneHook = null
                    }
                }.also { main.postDelayed(it, 1000) })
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
