package com.yanchi.music.data.source.douyin

import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.WebViewInfo
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * 抖音「常驻签名页」。
 *
 * 为什么：现签每次都要 `makeWeb` + `loadUrl` + 等 webmssdk 初始化，抖音首页几 MB JS，
 * 这一套固定成本 3–8 秒，比签名本身还贵。真正需要每次重来的只有「进到那条视频页」，
 * 而 WebView 的引擎、webmssdk 的全局、cookie 都不需要重建。
 *
 * 所以：App 启动后常驻一个已经打开过抖音首页的 WebView，把它当作签名引擎。
 *   - 签到要评论/主页时，直接在这上面 `loadUrl(pageUrl)`，省掉建页 + 首次初始化；
 *   - 同一条视频连续刷新时更省，页面已经在那儿，连 loadUrl 都不用。
 *
 * 三条约束：
 *  1. 一次只服务一个任务（[mutex]），并发时后到的走冷路径 —— 两个任务抢一个页面会互相打断；
 *  2. renderer 崩了 / 抓取失败就销毁重建，不带着坏状态硬撑；
 *  3. 内存是常态占用（用户明确说过真机内存够）。
 */
internal object DyWarm {

    private const val HOME = "https://www.douyin.com/"

    /** 一次只服务一个现签任务 */
    val mutex = Mutex()

    private var web: WebView? = null
    private var ua: String = ""

    /** App 启动时预热：把首页开起来，之后第一次点评论就不用等引擎初始化 */
    suspend fun prewarm() {
        if (!mutex.tryLock()) return
        try {
            val ctx = HiddenShell.host().context.applicationContext
            if (WebViewInfo.tooOld(ctx)) {
                YLog.w("douyin", "内核 ${WebViewInfo.short(ctx)} 太旧，不预热签名页")
                return
            }
            ensure(ctx, desktop = true)
        } catch (t: Throwable) {
            YLog.w("douyin", "预热签名页失败：${t.message}")
        } finally {
            mutex.unlock()
        }
    }

    /** 拿常驻页；UA 不符或已被销毁就重建。返回 null 表示建不出来。 */
    suspend fun ensure(ctx: Context, desktop: Boolean): WebView? {
        val want = if (desktop) HiddenShell.UA_DESKTOP else HiddenShell.UA_ANDROID
        web?.let { w ->
            if (ua == want && w.parent != null) return w
            drop()
        }
        val box = HiddenShell.host()
        val w = HiddenShell.makeWeb(ctx, want)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = IdleClient
        HiddenShell.injectCookies("www.douyin.com")
        HiddenShell.attach(box, w)
        w.loadUrl(HOME)
        web = w
        ua = want
        YLog.i("douyin", "常驻签名页开始加载抖音首页（之后现签不再新建 WebView）")
        return w
    }

    fun drop() {
        val w = web ?: return
        web = null
        ua = ""
        HiddenShell.cleanup(w)
        YLog.i("douyin", "常驻签名页已销毁")
    }

    /** 空闲时的 client：只负责「崩了就把自己扔掉」，抓请求的 client 由 DyPage 临时换上 */
    private val IdleClient = object : WebViewClient() {
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            YLog.w("douyin", "常驻签名页 renderer 崩了 didCrash=${detail.didCrash()}，销毁重建")
            drop()
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            YLog.i("douyin", "常驻页完成 $url")
            // 顺手跑一次签名 SDK 自检。延迟 2.5s 是有原因的：首页脚本算完 __ac_signature
            // 会自己 `location.reload()` 一次，立刻查必然是「SDK 在、签名没有」的假阴性。
            CoroutineScope(Dispatchers.Main).launch {
                delay(2_500)
                DySelfCheck.check(view, "常驻页")
            }
        }
    }
}
