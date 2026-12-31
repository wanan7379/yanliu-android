package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlin.coroutines.resume

/**
 * 取直播弹幕 WebSocket 的 `signature`（X-Bogus）。
 *
 * 抖音的 ws 地址最后一段 `signature` 由页面里的 `webmssdk` 算（`byted_acrawler.frontierSign`），
 * 纯 HTTP 算不出来 —— 和搜索、关注一样，只能借一个真页面。这里开的是**房间页**：
 * 它和 ws 同站、同 cookie，`frontierSign` 算出来的签名才对得上。
 *
 * 注意：**这条链路没有真机实测过**。房间页能不能在无登录态下把 `frontierSign` 初始化出来、
 * ws 是否还额外校验 `ttwid`，都要第一次真跑时看日志（[YLog] 里搜「抖音弹幕」）。
 * 签名拿不到时不硬连，直接让上层停在「没有弹幕」，不闪错误。
 */
internal object DouyinWsSign {

    /** 和 [DyXhr] 共用一把闸：同一时刻只开一个隐藏页，别和搜索抢 */
    private const val WAIT_MS = 25_000L

    suspend fun sign(pageUrl: String, wsUrl: String): String =
        DySignPool.gate.withLock { inner(pageUrl, wsUrl) }

    private suspend fun inner(pageUrl: String, wsUrl: String): String = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        withTimeoutOrNull(WAIT_MS + 10_000) {
            suspendCancellableCoroutine { cont ->
                val web = HiddenShell.makeWeb(box.context, HiddenShell.UA_DESKTOP_LINUX)
                var done = false
                var injected = false
                val t0 = System.currentTimeMillis()
                fun finish(v: String, why: String) {
                    if (done) return
                    done = true
                    YLog.i(
                        "douyin",
                        "抖音弹幕签名 ${v.length} 字符（$why，${System.currentTimeMillis() - t0}ms）",
                    )
                    if (cont.isActive) cont.resume(v)
                    HiddenShell.cleanup(web)
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, d: RenderProcessGoneDetail): Boolean {
                        finish("", "renderer 崩了")
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (injected) return
                        injected = true
                        // 和 XHR 那条一样：secsdk 是异步起来的，太早调 frontierSign 只会拿到空串
                        HiddenShell.main.postDelayed({
                            if (done) return@postDelayed
                            view.evaluateJavascript(script(wsUrl)) { r ->
                                finish(unquote(r), "frontierSign")
                            }
                        }, 2500)
                    }
                }
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                HiddenShell.injectCookies("live.douyin.com")
                HiddenShell.attach(box, web)
                web.loadUrl(pageUrl)
                HiddenShell.main.postDelayed({
                    finish("", "超时：页面侧没回签名")
                }, WAIT_MS)
            }
        } ?: ""
    }

    /**
     * 算签名。三种形参依次试（[DySelfCheck] 里实测过：带 `X-MS-STUB` 的那种能出 `X-Bogus`），
     * 哪种先出东西用哪种。
     */
    private fun script(wsUrl: String): String {
        val u = wsUrl.replace("\\", "\\\\").replace("'", "\\'")
        return """
(function(){
  try{
    var a=window.byted_acrawler;
    if(!a||typeof a.frontierSign!=='function') return '';
    var tries=[
      function(){ return a.frontierSign({url:'$u',headers:{'X-MS-STUB':''}}); },
      function(){ return a.frontierSign({url:'$u'}); },
      function(){ return a.frontierSign('$u',''); }
    ];
    for(var i=0;i<tries.length;i++){
      try{
        var r=tries[i]();
        if(r&&typeof r==='object'&&r['X-Bogus']) return String(r['X-Bogus']);
        if(typeof r==='string'&&r.length>8) return r;
      }catch(e){}
    }
    return '';
  }catch(e){ return ''; }
})()
        """.trimIndent()
    }

    /** `evaluateJavascript` 回的是 JSON 字面量：字符串带引号、可能带转义 */
    private fun unquote(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.length < 2 || s == "null" || !s.startsWith("\"")) return ""
        return runCatching { org.json.JSONTokener(s).nextValue() as? String ?: "" }.getOrDefault("")
    }

    /** ws 参数里要的 `user_unique_id`：有就带上，没有传 0（页面里拼的是 localStorage 那份） */
    fun userUniqueId(): String {
        val cookie = CookieStore.cookieFor("live.douyin.com").orEmpty()
        val m = Regex("""(?:^|;\s*)ODIN_TTWID=(\d{6,})""").find(cookie)
        return m?.groupValues?.get(1) ?: "0"
    }
}
