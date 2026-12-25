package com.yanchi.music.core.bridge

import android.graphics.Bitmap
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 通用「借页面身份」：`via = web` 的执行端。
 *
 * 有一类站点，纯 HTTP 无论怎么复刻签名都过不去：它要的不是某个参数，而是**这台浏览器本身**
 * —— _uuid / b_lsid / buvid_fp 这类由页面 JS 现算、还绑 navigator/canvas 的东西。
 * 复刻它们等于自研浏览器指纹，根本没有维护底。
 *
 * 这里只做最通用的一件事：在目标页面的上下文里，把页面自己发出的那条请求复放一次，拿响应体。
 * 页面里的 fetch 天然带齐 cookie / referer / UA 和它自己算的签名，body 和浏览器里一模一样。
 *
 * 站点专用逻辑不在这里（抖音在 `:data` 的 `source/douyin`，懒人听书在 `source/lrts`）：
 * `:core` 只提供容器（[HiddenShell]）和这条通用通道。
 *
 * 代价（2026-12-26 宿主机真 Chrome 实测，不是推断）：打开喜马拉雅搜索页 DOM 就绪 1.16s、
 * 页面自己发出请求在 1.54s；手机上（SPA 渲染 + 首屏资源）通常 2~6s。所以**这条路只在
 * 别的手段都过不去时才用**，一次拿到的结果按 [GRAB_TTL_MS] 复用，不要每次请求都开页面。
 */
object HiddenWeb {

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
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(waitMs + 25_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(ctx, if (mobileUa) HiddenShell.UA_ANDROID else HiddenShell.UA_DESKTOP)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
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
                    HiddenShell.cleanup(web)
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
                        HiddenShell.main.postDelayed({
                            view.evaluateJavascript(clickJs) { r ->
                                YLog.i("web", "补点击 -> ${(r ?: "null").take(40)}")
                            }
                        }, 2500)
                    }
                }
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                cookieHost?.let { HiddenShell.injectCookies(it) }
                HiddenShell.attach(box, web)
                web.loadUrl(pageUrl)

                HiddenShell.main.post(object : Runnable {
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
                            HiddenShell.main.postDelayed(this, 500)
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
                            HiddenShell.main.postDelayed(this, 700)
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
                        HiddenShell.main.postDelayed(this, 500)
                    }
                }.also { HiddenShell.main.postDelayed(it, 800) })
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
