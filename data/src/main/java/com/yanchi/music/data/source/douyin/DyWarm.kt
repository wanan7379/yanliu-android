package com.yanchi.music.data.source.douyin

import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.auth.FpPrefs
import com.yanchi.music.core.auth.UaPrefs
import com.yanchi.music.core.bridge.DesktopFingerprint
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
 * 四条约束：
 *  1. 一次只服务一个任务（[mutex]），并发时后到的走冷路径 —— 两个任务抢一个页面会互相打断；
 *  2. renderer 崩了 / 抓取失败就销毁重建，不带着坏状态硬撑；
 *  3. 内存是常态占用（用户明确说过真机内存够）；
 *  4. **身份与登录页必须同一套**，且登录/退出/Hook 期间让位（[hold] / [release]）。
 *
 * 第 4 条是 2026-12-31 查真机日志查出来的：登录页用（Windows）桌面 UA 去登，常驻页用
 * 移动 Android UA 刷同一个 `douyin.com`，两条身份往**同一份 localStorage / cookie 罐**写
 * `s_v_web_id`、`msToken` 这类设备标识。登录页读到的就是移动身份那份，等于「桌面 UA 带着
 * 移动设备 id」去登录 —— 服务端发得出会话（设备详情里记着「验证码登录」）却始终认游客
 * （`profile/self` 回 8、`webcast/user/me` 回 20003），登录后 Cookie 涨到 16688、一次导航
 * 又缩回游客那 148 键。
 *
 * 所以：UA 与指纹一律跟随登录页的选择（[UaPrefs] / [FpPrefs]），不再自己固定一套；
 * 建页时也不再 `injectCookies` 回灌 CookieStore 里那份旧串 —— 那会把旧 sessionid 写回罐，
 * 与页面新签发的并存，服务端取到旧的就一直判游客，而判游客又不落库，闭环永久。
 */
object DyWarm {

    private const val HOME = "https://www.douyin.com/"
    private const val SOURCE = "douyin"

    /** 一次只服务一个现签任务 */
    val mutex = Mutex()

    private var web: WebView? = null
    private var ua: String = ""
    /** 建这个页面时的「指纹对齐」开关值：UA 一样但指纹开关变了也要重建 */
    private var fpAt: Boolean = false

    /** 上次往签名池里塞预热签名的时间（0 = 还没塞过） */
    @Volatile
    private var warmAt: Long = 0L

    /**
     * 让位计数。登录页 / 退出清理 / Hook 各 hold 一次，减到 0 才允许重建。
     *
     * 为什么是计数不是布尔：用户可能从登录页直接退到设置页退出登录，两段会重叠。
     */
    @Volatile
    private var holds = 0

    @Volatile
    private var holdWho: String = ""

    fun isHeld(): Boolean = holds > 0

    /** 让常驻页退场：立刻销毁，且在 release 之前不再重建 */
    @Synchronized
    fun hold(tag: String) {
        holds++
        holdWho = if (holdWho.isBlank()) tag else "$holdWho+$tag"
        drop()
        YLog.i("douyin", "常驻签名页让位（$tag，计数 $holds）—— 这段时间抖音存储只有登录页在写")
    }

    /** 解除让位；计数归零时按「有没有会话」决定立刻重建还是继续销毁 */
    @Synchronized
    fun release(tag: String) {
        if (holds > 0) holds--
        holdWho = holdWho.replace(tag, "").trim('+')
        if (holds > 0) {
            YLog.i("douyin", "常驻签名页仍让位中（$tag 已退出，剩 $holds）")
            return
        }
        if (hasSession()) {
            YLog.i("douyin", "常驻签名页复位：罐里有 sessionid，立刻重建")
            CoroutineScope(Dispatchers.Main).launch { prewarm() }
        } else {
            // 用户明确要求：没有抖音登录态就别养着它。等真要用（评论/弹幕现签）再按需建。
            drop()
            YLog.i("douyin", "常驻签名页不复位：罐里没有 sessionid（无登录态），需要现签时再按需建")
        }
    }

    /** 罐里有没有会话：只看 CookieManager 当前状态，不看 CookieStore 那份旧的 */
    private fun hasSession(): Boolean = runCatching {
        val ck = CookieManager.getInstance().getCookie("https://www.douyin.com/").orEmpty()
        // 必须 32 位十六进制：游客会话也是 `sessionid=` 开头、也是 32 位，这里挡不住；
        // 但拼接串（91 位）能挡住 —— 以前只看长度，把拼接串也当成了登录态，
        // 于是 p=8 还照样重建常驻页（06:05:01 那次「罐里有 sessionid，立刻重建」）。
        ck.split(';').any {
            val kv = it.trim()
            kv.startsWith("sessionid=") && com.yanchi.music.core.auth.WebCookieBridge.isSid(kv.substringAfter('=').trim())
        }
    }.getOrDefault(false)

    /** App 启动时预热：把首页开起来，之后第一次点评论就不用等引擎初始化 */
    suspend fun prewarm() {
        // 无登录态不养常驻页：启动预热只在罐里有会话时才做
        if (!hasSession()) {
            YLog.i("douyin", "跳过启动预热：当前无抖音登录态，不为游客养常驻页")
            return
        }
        if (!mutex.tryLock()) return
        try {
            val ctx = HiddenShell.host().context.applicationContext
            if (WebViewInfo.tooOld(ctx)) {
                YLog.w("douyin", "内核 ${WebViewInfo.short(ctx)} 太旧，不预热签名页")
                return
            }
            ensure(ctx)
        } catch (t: Throwable) {
            YLog.w("douyin", "预热签名页失败：${t.message}")
        } finally {
            mutex.unlock()
        }
    }

    /** 与登录页同一套身份：UA 跟随登录页开关，指纹跟随对齐开关 */
    private fun uaFor(): String =
        if (UaPrefs.isDesktop(SOURCE, true)) HiddenShell.UA_DESKTOP else HiddenShell.UA_ANDROID

    /**
     * 拿常驻页；UA 与登录页不一致或已被销毁就重建。返回 null 表示建不出来（含让位中）。
     *
     * 这里**不灌 CookieStore**：罐里那份由页面自己维护，我们只在用户主动导入登录态时写。
     * 以前每次 ensure 都 `injectCookies("www.douyin.com")`，把旧 sessionid 回灌进罐，
     * 与页面新签发的那份并存 —— 服务端取到旧的就判游客，而判游客又不落库，闭环。
     */
    suspend fun ensure(ctx: Context): WebView? {
        if (isHeld()) {
            YLog.w("douyin", "常驻签名页让位中（$holdWho），不建页")
            return null
        }
        val want = uaFor()
        val wantFp = FpPrefs.isAligned(SOURCE)
        web?.let { w ->
            if (w.parent != null && ua == want && fpAt == wantFp) return w
            if (fpAt != wantFp) {
                YLog.i("douyin", "常驻签名页指纹开关变了（$fpAt → $wantFp），销毁重建")
            }
            if (ua != want) {
                YLog.i("douyin", "常驻签名页 UA 变了（${ua.take(40)} → ${want.take(40)}），销毁重建")
            }
            drop()
        }
        val box = HiddenShell.host()
        val w = HiddenShell.makeWeb(ctx, want)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = IdleClient
        HiddenShell.attach(box, w)
        w.loadUrl(HOME)
        web = w
        ua = w.settings.userAgentString ?: ""
        fpAt = wantFp
        YLog.i(
            "douyin",
            "常驻签名页开始加载抖音首页（身份与登录页一致：UA ${ua.take(70)}，指纹对齐 " +
                "${if (FpPrefs.isAligned(SOURCE)) "开" else "关"}）",
        )
        return w
    }

    fun drop() {
        val w = web ?: return
        web = null
        ua = ""
        HiddenShell.cleanup(w)
        YLog.i("douyin", "常驻签名页已销毁")
    }

    /** 空闲时的 client：负责挂指纹、崩了自己扔掉、顺手截签名；抓请求的 client 由 DyPage 临时换上 */
    private val IdleClient = object : WebViewClient() {

        /** 指纹必须最早注入：onPageStarted 那一刻文档已建、页面脚本还没跑 */
        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (FpPrefs.isAligned(SOURCE)) DesktopFingerprint.inject(view, "douyin")
        }

        /**
         * 预热顺手截一条签名入池。
         *
         * 为什么值得：打开评论时若池里一条签名都没有，「借签」那级就没有任何东西可借，
         * 只能老老实实开页面等 15 秒。而抖音首页一加载就会自己发一堆带 `a_bogus` 的 XHR ——
         * 顺手记一条，App 启动后评论就能走借签（几百毫秒），不必每次开页。
         *
         * 只截 `/aweme/v1/web/` 下的接口请求，静态资源和埋点不管；20 分钟最多截一条
         * （签名 TTL 30 分钟，留 10 分钟余量），避免每条请求都写一遍。
         */
        override fun shouldInterceptRequest(
            view: WebView,
            request: android.webkit.WebResourceRequest,
        ): android.webkit.WebResourceResponse? {
            runCatching {
                val now = System.currentTimeMillis()
                if (now - warmAt < 20 * 60 * 1000L) return null
                val u = request.url.toString()
                if (u.contains("a_bogus=") && u.contains("/aweme/v1/web/")) {
                    warmAt = now
                    DySignPool.put("warm", u, request.method)
                    YLog.i(
                        "douyin",
                        "预热顺手抓到一条签名入池（${u.substringAfter("/aweme/v1/web/").take(32)}，${u.length} 字符）",
                    )
                }
            }
            return null
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            YLog.w("douyin", "常驻签名页 renderer 崩了 didCrash=${detail.didCrash()}，销毁重建")
            drop()
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            YLog.i("douyin", "常驻页完成 $url")
            if (FpPrefs.isAligned(SOURCE)) {
                DesktopFingerprint.inject(view, "douyin")
                DesktopFingerprint.probe(view, "douyin", "常驻页已就绪")
            }
            // 顺手跑一次签名 SDK 自检。延迟 2.5s 是有原因的：首页脚本算完 __ac_signature
            // 会自己 `location.reload()` 一次，立刻查必然是「SDK 在、签名没有」的假阴性。
            CoroutineScope(Dispatchers.Main).launch {
                delay(2_500)
                DySelfCheck.check(view, "常驻页")
            }
        }
    }
}
