package com.yanchi.music.core.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CompletableDeferred

/**
 * 隐藏 WebView 的容器与工厂，不含任何站点业务逻辑。
 *
 * 只回答四个问题：往哪儿挂、用什么 UA 开、怎么灌登录态、用完怎么收。
 * 「哪个站该怎么借」属于源层（`:data`），`:core` 不该知道抖音是谁。
 *
 * 为什么需要隐藏 WebView：两类事纯 HTTP 做不了 ——
 *  1. 依赖 navigator/canvas 指纹的签名（抖音 a_bogus、B 站 buvid_fp）；
 *  2. 页面自己签出来的直链（懒人听书的腾讯长音频 vkey）。
 *
 * 必须 attach 到窗口（哪怕 1dp、透明、挂在屏幕外），否则 Chromium 不给跑 JS。
 */
object HiddenShell {

    /** 手机端 UA：与 Http.UA 同串，站点按它下发移动端接口 */
    const val UA_ANDROID =
        "Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /** 桌面端 UA：抖音、B 站的部分接口只认桌面端（移动端页面的 webmssdk 另有分支） */
    const val UA_DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /**
     * Linux 桌面 UA：与真机 WebView 的 `navigator.platform`（`Linux aarch64`）自洽。
     *
     * 抖音 web 按 UA 分两套：移动 UA 会把 `www.douyin.com/video/{id}` 302 到 `m.douyin.com/share/video/{id}`，
     * 那是纯 SSR 分享页、一条 `/aweme/v1/` 都不发，还会拉起 `snssdk1128://` 深链把页面换成错误页；
     * Linux 桌面 UA 则停在原页，评论区正常、`comment/list` 正常发。
     *
     * 不用 [UA_DESKTOP]（Windows）：它与 Linux 内核、`Linux aarch64` 自相矛盾，环境不自洽时只给首页壳。
     */
    const val UA_DESKTOP_LINUX =
        "Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 所有 WebView 回调都必须回主线程，统一从这里 post */
    val main: Handler = Handler(Looper.getMainLooper())

    private val ready = CompletableDeferred<Unit>()
    private var container: FrameLayout? = null

    fun bind(box: FrameLayout) {
        container = box
        if (!ready.isCompleted) {
            ready.complete(Unit)
            runCatching { WebViewInfo.logOnce(box.context) }
        }
    }

    fun isReady(): Boolean = ready.isCompleted

    /** 挂载点：没 bind 就一直等（App 启动时 AppScaffold 会绑） */
    suspend fun host(): FrameLayout {
        ready.await()
        return container ?: error("HiddenShell 容器还没挂上")
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * @param ua 传 null = 不覆盖 UA，用内核自己的真实 UA。
     *
     * 抖音那条链必须用 null：UA 写 Windows 而机器是 Linux 时，标题空、评论按钮 0 个、
     * `comment/list` 一条都不发；用真实 Linux UA 则全部正常。站点会比对「UA 声称的环境」
     * 与 navigator.platform / screen 是否自洽，不自洽就只给首页壳。
     */
    fun makeWeb(ctx: Context, ua: String?): WebView {
        val w = WebView(ctx)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.databaseEnabled = true
        w.settings.cacheMode = WebSettings.LOAD_DEFAULT
        w.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        if (ua != null) w.settings.userAgentString = ua
        w.setBackgroundColor(0x00000000)
        return w
    }

    /** 挂进容器。尺寸给固定值而不是 wrap_content：0 尺寸的 WebView 会被 Chromium 降频 */
    fun attach(box: FrameLayout, web: WebView) {
        box.addView(web, FrameLayout.LayoutParams(1080, 1920))
    }

    /**
     * 把 CookieStore 里的登录态灌进 WebView（WebView 不认我们自己保存的那份）。
     *
     * 只写当前 host 会漏：`sessionid` 真身挂在 `.douyin.com`，登录在 `www` 做、页面却在 `live`，
     * host-only 写进去直播页照样显示「登录」。所以同二级域再补一份带 `domain=.*` 的。
     */
    fun injectCookies(hostName: String) {
        val raw = CookieStore.cookieFor(hostName) ?: return
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val root = hostName.split('.').takeLast(2).joinToString(".")
        val shared = root.contains('.') && root != hostName
        raw.split(';').forEach { part ->
            val kv = part.trim()
            if (kv.contains('=') && kv.isNotBlank()) {
                cm.setCookie("https://$hostName/", kv)
                if (shared) cm.setCookie("https://$root/", "$kv; domain=.$root; path=/")
            }
        }
        cm.flush()
    }

    /** 当前这个 WebView 认到的 cookie（页面自己写的也算，比 CookieStore 全） */
    fun cookieOf(hostName: String): String = runCatching {
        CookieManager.getInstance().getCookie("https://$hostName/")
    }.getOrNull().orEmpty()

    fun cleanup(w: WebView?) {
        w ?: return
        runCatching {
            w.stopLoading()
            (w.parent as? FrameLayout)?.removeView(w)
            w.destroy()
        }
    }
}
