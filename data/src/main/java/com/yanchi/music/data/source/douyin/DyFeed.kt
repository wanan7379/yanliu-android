package com.yanchi.music.data.source.douyin

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.WebIdentity
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.webview.DouyinHook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

/**
 * 抖音推荐流。
 *
 * 三条路，先快后慢：
 *  1. **裸 POST**：带登录态 cookie、不带签名（[byBare]）—— 实测 200 / 2.85MB / 52 条，最省；
 *  2. **签名池**：复用页面截到的签名 URL，换个 path/参数复放（[byPool]）；
 *  3. **现签**：上面都不行才开页面，让页面自己发 `module/feed`，hook 读响应体（[byPage]）。
 *
 * 2026-12-15 真机日志暴露两个浪费：一次进视频流有 **8 个调用者**各要一份 feed
 * （`[douyin] feed 拿到 3127533 字节` 打了 8 遍），而且从「Cookie 已写入」到「feed 拿到」
 * 整整 19 秒。所以这里加 30 分钟短缓存 + 排队后二次命中：一次现签只开一个 WebView 抓 3MB，
 * 其余调用者直接复用。直链有时效，到期才值得重签（`force` 由「重试/重签」路径显式传）。
 */
internal object DyFeed {

    /** feed 独有、必须补的 4 个参数（实测最小集；环境参数和签名从签名 URL 照搬就够了） */
    private val ADD = listOf(
        "module_id" to "3003101",
        "refer_type" to "10",
        "pull_type" to "0",
        "use_lite_type" to "2",
    )

    /** 借别人的签名 URL 拼 feed 时要剔掉的业务参数（这些是 comment/profile/post 自己的） */
    private val OTHER_KEYS = listOf(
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

    /** refresh_index 自增：同一条签名反复拉，靠它换一批内容（实测服务端只认它变没变） */
    private var refresh = 0

    /** 现签结果缓存：和签名池统一 30 分钟（一条签名在 30 分钟内可反复换 refresh_index 拉） */
    private var feedAt = 0L
    private var feedBody: String? = null

    private fun fresh(): String? {
        val b = feedBody ?: return null
        return if (System.currentTimeMillis() - feedAt < DySignPool.TTL_MS) b else null
    }

    /**
     * @param force 强制重抓（用户点「重试/重签」时传）
     * @param fresh true = 不走「30 分钟内的同一份 body」缓存，但仍然走签名池。
     *              视频流翻页必须用它：签名能复用 30 分钟，**内容不能** —— 不换 refresh_index
     *              拿回来的是同一批 12 条，翻页会看着像"没加载下一页"。
     */
    suspend fun json(count: Int = 20, force: Boolean = false, fresh: Boolean = false): String? {
        if (!force && !fresh) fresh()?.let {
            YLog.i("douyin", "feed 复用 ${(System.currentTimeMillis() - feedAt) / 1000}s 前的现签（不重抓）")
            return it
        }
        if (DySignPool.gate.isLocked) {
            DySignPool.waiting++
            YLog.i("douyin", "已有现签在跑，这次排队等（第 ${DySignPool.waiting} 个）")
        }
        return DySignPool.gate.withLock {
            DySignPool.waiting = 0
            // 排队期间前一个调用者可能已经抓好，别再开第二个 WebView
            if (!force && !fresh) fresh()?.let {
                YLog.i("douyin", "feed 排队结束，直接用前一次的现签")
                return@withLock it
            }
            val t0 = System.currentTimeMillis()
            // 第一优先：裸 POST。带登录态 cookie、不带任何签名 —— 2026-12-26 宿主机实测
            // 200 / 2.85MB / 52 条 aweme_list（没有 a_bogus、也没有 msToken 就过了）。
            // 这条能过的时候，原来「开页面抓 hook 约 19 秒」整条路都不必走。
            val ck = WebIdentity.of("www.douyin.com", HiddenShell.UA_DESKTOP)?.cookie
                ?: HiddenShell.cookieOf("www.douyin.com")
            byBare(count, ck)?.let {
                feedBody = it
                feedAt = System.currentTimeMillis()
                YLog.i("douyin", "feed 裸 POST ${System.currentTimeMillis() - t0}ms（不开页、不签名）")
                return@withLock it
            }
            // 第二优先：签名池里现成的 URL，换个 path/参数复放
            byPool(count, ck)?.let {
                feedBody = it
                feedAt = System.currentTimeMillis()
                YLog.i("douyin", "feed 复用签名池，${System.currentTimeMillis() - t0}ms（本次没开页面）")
                return@withLock it
            }
            val body = byPage(count)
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

    /**
     * 裸 POST：只带登录态 cookie 和桌面 UA，**不带任何签名**。
     *
     * 2026-12-26 实测（宿主机、App 导出的真实登录态）：
     * `aweme/v2/web/module/feed/?device_platform=webapp&aid=6383&channel=channel_pc_web`
     * `&module_id=3003101&count=10&refresh_index=1` POST 空 body
     * → **200 / 2,847,927 字节 / 52 条 aweme_id / has_more=1**，全程没有 a_bogus、没有 msToken。
     *
     * 之前认定「必须签名」是没登录态时的观测；带账号之后风控宽松了。风控随时会变，
     * 所以失败照常降级：裸 POST → 签名池 → 开页现签。
     */
    private suspend fun byBare(count: Int, cookie: String): String? {
        if (cookie.isBlank()) return null
        val url = "https://www.douyin.com/aweme/v2/web/module/feed/" +
            "?device_platform=webapp&aid=6383&channel=channel_pc_web" +
            "&module_id=3003101&count=$count&refresh_index=${++refresh}"
        val body = DySignPool.replay(url, "POST", cookie = cookie) ?: return null
        val code = runCatching { org.json.JSONObject(body).optInt("status_code", -1) }.getOrNull() ?: return null
        if (code != 0 || !body.contains("\"aweme_list\"")) return null
        YLog.i("douyin", "feed 裸 POST 成功 ${body.length} 字节（无签名）")
        return body
    }

    /**
     * 零开页拿 feed：拿签名池里的 URL 当模板，把 path 换成 `module/feed`、剔掉源接口的业务参数、
     * 补 4 个 feed 参数，POST 出去。
     *
     * 关键细节：**逐 token 字符串级处理**，不对 query 做 decode/re-encode —— a_bogus 里带 `/`、`+`，
     * 过一遍 Uri 编解码就会被改坏。
     */
    private suspend fun byPool(count: Int, cookie: String): String? {
        val src = DySignPool.get("module/feed") ?: DySignPool.get("comment/list") ?: return null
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
                k in OTHER_KEYS -> Unit
                else -> rebuilt.append(t).append('&')
            }
        }
        if (!hasCount) rebuilt.append("count=").append(count).append('&')
        rebuilt.append("refresh_index=").append(++refresh).append('&')
        ADD.forEach { (k, v) -> rebuilt.append(k).append('=').append(v).append('&') }
        val url = "https://www.douyin.com/aweme/v2/web/module/feed/?" + rebuilt.trimEnd('&')
        val body = DySignPool.replay(url, "POST", cookie = cookie) ?: return null
        val code = runCatching { org.json.JSONObject(body).optInt("status_code", -1) }.getOrNull() ?: return null
        if (code != 0 || !body.contains("\"aweme_list\"")) return null
        YLog.i("douyin", "feed 走签名池 POST 复放（没开页面）：${body.length} 字节")
        return body
    }

    /**
     * 现签：页面在站内自己发 `module/feed`（实测桌面 UA 带登录态 +6.2s 才发）。
     * 这条 path 在 v2 上原生复放会 404 `Unsupported path(Janus)`，所以以 hook 读响应体为准；
     * `shouldInterceptRequest` 只用来存签名池（拿到一条之后 30 分钟内不用再开页面）。
     *
     * 2026-12-15 两个改动：
     *  - hook 的注入从「onPageFinished 再等 2.5s」提前到「onPageStarted 后 800ms 先试一次」，
     *    否则首屏那条 feed 早就发完了，只能等滚动触发的下一次（旧逻辑实测 37s 才放弃）；
     *  - `shouldInterceptRequest` 只记「页面第一次发 feed 是第几毫秒」，不拿它做复放。
     */
    private suspend fun byPage(count: Int = 20): String? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        val t0 = System.currentTimeMillis()
        withTimeoutOrNull(27_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_ANDROID)
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var firstFeedAt = -1L
                fun finish(s: String?, why: String) {
                    if (done) return
                    done = true
                    YLog.i("douyin", "feed 结束（$why）：${s?.length ?: 0} 字节")
                    if (cont.isActive) cont.resume(s)
                    HiddenShell.cleanup(web)
                }
                val hookJs = DouyinHook.script(ctx)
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
                            HiddenShell.main.postDelayed(this, 1800)
                        }
                    }
                    HiddenShell.main.postDelayed(tick, 1200)
                }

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
                        if (u.contains("/tab/feed") || u.contains("/module/feed")) {
                            // 顺手存进签名池：feed 是 POST，拿到一条之后 30 分钟内都不用再开页面
                            DySignPool.put("module/feed", u, request.method)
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
                        HiddenShell.main.postDelayed({ installHook(view, "早期") }, 800)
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
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                HiddenShell.injectCookies("www.douyin.com")
                val ck = HiddenShell.cookieOf("www.douyin.com")
                YLog.i("douyin", "Cookie 已写入 ${ck.length} 字符")
                HiddenShell.attach(box, web)
                web.loadUrl("https://www.douyin.com/?recommend=1")

                // 每 600ms 一轮，只读页面 hook 截到的响应体
                HiddenShell.main.post(object : Runnable {
                    private var ticks = 0
                    override fun run() {
                        if (done) return
                        if (ticks++ > 42) {
                            finish(
                                null,
                                "超时 ${ticks * 600}ms 没截到 feed（页面首次发请求=" +
                                    "${if (firstFeedAt < 0) "从没发" else "+${firstFeedAt}ms"}）",
                            )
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
                        if (!done) HiddenShell.main.postDelayed(this, 600)
                    }
                }.also { HiddenShell.main.postDelayed(it, 400) })
            }
        }
    }
}
