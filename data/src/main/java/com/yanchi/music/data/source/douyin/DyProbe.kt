package com.yanchi.music.data.source.douyin

import android.graphics.Bitmap
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 手动跑一份现签脚本：打开抖音首页 → 注入这段 JS → 每 3.5 秒轻推一次。
 *
 * 结果不靠 evaluateJavascript 回调带回来（页面忙时它会回 null），而是让页面把整段报告
 * 写进 `document.title`，这里读 WebView 的 title；同时走 console 分片兜底。
 * 这是设置页的「自定义 hook 调试」按钮用的，属于诊断工具，不是业务链路。
 */
internal object DyProbe {

    suspend fun run(
        js: String,
        seconds: Int = 40,
        ua: String? = null,
        /**
         * 从哪个页面起跑。默认是推荐流首页；要做直播接口取证就得起在 `live.douyin.com` ——
         * `webcast` 接口的 CORS 只认直播域，从 www 页面上跨域必然被挡。
         */
        pageUrl: String = "https://www.douyin.com/?recommend=1",
    ): String =
        withContext(Dispatchers.Main) {
            val box = HiddenShell.host()
            val ctx = box.context.applicationContext
            // Hook 取证期间让常驻签名页退场：取证页同样打开 douyin.com，它往同一个 localStorage
            // 写 ttwid / s_v_web_id，两条身份同时写等于给取证页面塞一份别人的设备身份。
            // finally 保证超时/取消也能复位，不然计数漏减会让常驻页永久不再建。
            DyWarm.hold("hook")
            try {
            withTimeoutOrNull(seconds * 1000L + 20_000L) {
                suspendCancellableCoroutine<String> { cont ->
                    // 默认用内核真实 UA：伪造 UA 与真机指纹矛盾时，acrawler 只给首页壳
                    val web = HiddenShell.makeWeb(ctx, ua)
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
                        HiddenShell.cleanup(web)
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
                                "return 'sent';})()",
                        ) { r -> YLog.i("hook", "报告发送 -> $r") }
                        HiddenShell.main.postDelayed({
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
                            HiddenShell.cleanup(view)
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
                            HiddenShell.main.postDelayed({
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
                                            else HiddenShell.main.postDelayed(this, 3500)
                                        }
                                    }
                                }
                                HiddenShell.main.postDelayed(tick, 2500)
                            }, 2500)
                        }
                    }
                    cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                    val host = runCatching { java.net.URI(pageUrl).host }.getOrNull() ?: "www.douyin.com"
                    HiddenShell.injectCookies(host)
                    val ckRaw = HiddenShell.cookieOf(host)
                    val loginKeys = listOf("sessionid", "sid_guard", "uid_tt", "passport_csrf_token")
                    val hit = loginKeys.filter { ckRaw.contains("$it=") }
                    ckInfo = "Cookie ${ckRaw.length} 字符·登录字段 ${hit.size}/${loginKeys.size}" +
                        if (hit.isEmpty()) "" else "（${hit.joinToString("/")}）"
                    YLog.i("hook", "注入后 $ckInfo，UA=${web.settings.userAgentString}")
                    HiddenShell.attach(box, web)
                    // head 提前填上：注入脚本若自己带回了结果（console 分片先到），
                    // 那时 snap 还没跑，head 空着就看不到「Cookie 有没有灌进去」这条关键诊断
                    head = "$ckInfo｜"
                    web.loadUrl(pageUrl)
                    HiddenShell.main.postDelayed({
                        if (!done) snap("注入 $reply｜超时 ${seconds}s")
                    }, seconds * 1000L + 5000L)
                }
            } ?: "整体超时：WebView 没在限定时间内给结果"
            } finally {
                DyWarm.release("hook")
            }
        }
}
