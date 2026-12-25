package com.yanchi.music.data.source.douyin

import android.graphics.Bitmap
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.webview.DouyinHook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

/**
 * 抖音搜索。
 *
 * **没有可复用的签名** —— 搜索的 a_bogus 跟 keyword 绑在一起，换一个词就废。
 * 所以只能开搜索页让页面自己搜，hook 读它自己的响应体（`DouyinHook.SEARCH`）。
 *
 * 顺带在 `shouldInterceptRequest` 里记真实请求的**参数表**：搜索签名能不能像 comment 那样复用，
 * 就取决于这份表（换 keyword 要不要重签，一眼能看出来）。只打参数名和签名长度，不落 a_bogus 原值。
 */
internal object DySearch {

    /** @param kind `video` / `general`；返回页面那条 search 响应的原始 JSON（解析在调用方） */
    suspend fun json(keyword: String, kind: String = "video", waitMs: Long = 22_000): String? =
        DySignPool.gate.withLock { inner(keyword, kind, waitMs) }

    /** 搜索页会独占那个隐藏 WebView，所以和 feed 共用同一把闸，免得两个页面互相踩 */
    private suspend fun inner(keyword: String, kind: String, waitMs: Long): String? =
        withContext(Dispatchers.Main) {
            val box = HiddenShell.host()
            val ctx = box.context.applicationContext
            val pageUrl = "https://www.douyin.com/search/" + Uri.encode(keyword) + "?type=" + kind
            withTimeoutOrNull(waitMs + 15_000) {
                suspendCancellableCoroutine<String?> { cont ->
                    val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_ANDROID)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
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
                        HiddenShell.cleanup(web)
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
                            HiddenShell.main.postDelayed({
                                view.evaluateJavascript(DouyinHook.SEARCH) { r ->
                                    YLog.i("douyin", "搜索 hook -> ${(r ?: "").take(24)}")
                                }
                            }, 600)
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val u = request.url.toString()
                            if (u.contains("/general/search") || u.contains("/search/item")) {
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
                    cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                    HiddenShell.injectCookies("www.douyin.com")
                    HiddenShell.attach(box, web)
                    web.loadUrl(pageUrl)

                    HiddenShell.main.post(object : Runnable {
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
                            HiddenShell.main.postDelayed(self, 1200)
                        }
                    }.also { HiddenShell.main.postDelayed(it, 1200) })
                }
            }
        }
}
