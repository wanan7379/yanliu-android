package com.yanchi.music.data.source.lrts

import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * 懒人听书的音频直链只能现取。
 *
 * `vb.stream.tencentmusic.com/long/...m4a?vkey=` 是腾讯长音频现场签出来的，
 * web 端不提供取流接口（HTML 里连 vkey 都没有），只能在页面里点一下那一集，
 * 让页面自己发请求，再把 URL 抢下来。
 *
 * `res=<sectionId>`、`ttl=86400000`，所以拿到的 URL 24 小时有效，可以直接复用到播放器里。
 */
internal object LrtsWeb {

    /**
     * 打开书页 → 点第 index 集 → 劫下腾讯音乐长音频那条 m4a。
     * @return null 表示这次没抢到（页面没加载完 / 该集要付费 / 没登录）
     */
    suspend fun stream(bookId: String, index: Int): String? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(35_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_ANDROID)
                var done = false
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        YLog.w("web", "WebView renderer 崩了 didCrash=${detail.didCrash()}（版本太老或页面太重）")
                        if (!done && cont.isActive) { done = true; cont.resume(null) }
                        HiddenShell.cleanup(view)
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
                            HiddenShell.main.post {
                                if (cont.isActive) cont.resume(u)
                                HiddenShell.cleanup(web)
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
                                HiddenShell.main.postDelayed(this, 700)
                            }
                        }
                        HiddenShell.main.postDelayed(tick, 1500)
                    }

                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("lrts", "书页加载失败 $code $desc")
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        YLog.i("lrts", "打开 $url")
                    }
                }
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                HiddenShell.injectCookies("m.lrts.me")
                HiddenShell.attach(box, web)
                web.loadUrl("https://m.lrts.me/book/$bookId")
            }
        }
    }
}
