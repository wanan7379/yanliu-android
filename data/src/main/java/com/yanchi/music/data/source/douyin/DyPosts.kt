package com.yanchi.music.data.source.douyin

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * 抖音投稿翻页。
 *
 * `aweme/post` 的 a_bogus 跟整条 query 绑死，改 `max_cursor` 一个字就 403
 * （实测 `Blocked by ArgusSecurityPlugin Sign Invalid`），所以第 2 页起没有别的取法 ——
 * 只能打开用户主页、自己往下滚，把它发出的那条（`max_cursor` 非 0）截下来，验通了才存池。
 *
 * 一次开页页面通常会连发好几页，所以这里按 cursor 分组全收；池 key = `post:<sec_uid>:<cursor>`。
 */
internal object DyPosts {

    /**
     * @return 存成功的条数（0 表示这一趟什么都没拿到，界面上就该停住而不是空转）；null = 超时
     */
    suspend fun collect(secUid: String, want: Int = 3, waitMs: Long = 30_000): Int? =
        withContext(Dispatchers.Main) {
            val box = HiddenShell.host()
            val ctx = box.context.applicationContext
            withTimeoutOrNull(waitMs + 20_000) {
                suspendCancellableCoroutine<Int> { cont ->
                    // 用内核真实 UA：作者主页也是抖音页面，UA 与真机指纹矛盾时同样只给首页壳（投稿 0 条）
                    val web = HiddenShell.makeWeb(ctx, null)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                    val seen = Collections.synchronizedList(ArrayList<String>())
                    val checked = Collections.synchronizedSet(HashSet<String>())
                    val stored = AtomicInteger(0)
                    var done = false
                    var pages = 0
                    val t0 = System.currentTimeMillis()
                    var ua = HiddenShell.UA_DESKTOP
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
                        HiddenShell.cleanup(web)
                    }
                    web.webViewClient = object : WebViewClient() {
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
                            ua = view.settings.userAgentString ?: HiddenShell.UA_DESKTOP
                            ck = HiddenShell.cookieOf("www.douyin.com")
                            YLog.i("douyin", "作者页完成（第 $pages 次），开始往下滚催投稿")
                        }
                    }
                    cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                    HiddenShell.injectCookies("www.douyin.com")
                    HiddenShell.attach(box, web)
                    web.loadUrl(pageReferer)

                    HiddenShell.main.post(object : Runnable {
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
                                HiddenShell.main.postDelayed(self, 900)
                                return
                            }
                            val pending = synchronized(seen) { seen.toList() }
                                .filter { it !in checked }
                            if (pending.isEmpty()) {
                                // 页面还没发出新的 post 请求：滚到底，让它自己加载下一页
                                web.evaluateJavascript(
                                    "window.scrollTo(0,document.body.scrollHeight);document.body.scrollHeight",
                                ) { h -> YLog.i("douyin", "滚到底（$h）催投稿下一页") }
                                HiddenShell.main.postDelayed(self, 900)
                                return
                            }
                            val u = pending.first()
                            checked.add(u)
                            val cur = cursorOf(u) ?: run {
                                HiddenShell.main.postDelayed(self, 900)
                                return
                            }
                            busy = true
                            CoroutineScope(Dispatchers.IO).launch {
                                val body = DySignPool.replay(u, "GET", ua, ck, pageReferer)
                                busy = false
                                if (!body.isNullOrBlank() && body.length > 300 &&
                                    body.contains("aweme_list")
                                ) {
                                    DySignPool.put("post:$secUid:$cur", u, "GET")
                                    val n = stored.incrementAndGet()
                                    YLog.i("douyin", "投稿第 $n 页验通：max_cursor=$cur ${body.length} 字节")
                                    if (stored.get() >= want) finish("够 $want 页")
                                    else HiddenShell.main.postDelayed(self, 600)
                                } else {
                                    YLog.w("douyin", "这条投稿 URL 复放没数据（${body?.length ?: -1}），继续滚")
                                    HiddenShell.main.postDelayed(self, 600)
                                }
                            }
                        }
                    }.also { HiddenShell.main.postDelayed(it, 900) })
                }
            }
        }

    /** 从投稿 URL 里读 max_cursor；读不到就当这条废掉 */
    private fun cursorOf(url: String): Long? = runCatching {
        Regex("max_cursor=([0-9]+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
    }.getOrNull()
}
