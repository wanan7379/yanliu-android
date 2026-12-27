package com.yanchi.music.core.bridge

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
 * 在目标站点自己的页面里跑一段 JS，拿它 return 的结果。
 *
 * 为什么不是「随便找个地方跑 JS」：JS 里的 `fetch` 受同源策略约束。抖音、喜马拉雅那些接口
 * 要么校验 `Referer`/`Origin`，要么要页面 JS 现算的签名头（`a_bogus`、`xm-sign`、`wbi`）。
 * 只有在**该站自己的 origin** 里发请求，这些东西天然成立——这也是 0.18.50 定下的「借页面身份」。
 *
 * 回传为什么走 console：`evaluateJavascript` 的返回值在几十 KB 上会回 null（HiddenWeb 里
 * 踩过一次），所以和那边用同一套分片协议（`JSB|总片数` + `JS|序号|总片数|内容`）。
 *
 * 安全边界：脚本是**可执行代码**，谁写谁负责。厂内脚本随包走；外置那份只能由用户自己导入，
 * 导入入口就等于「安装一个源插件」，不做任何联网拉取。
 */
object JsRunner {

    private const val LOG = "js"

    /** `JSB|总片数`，整条必须只有这个形状——页面自己的 console.log 不能冒充协议头 */
    private val JSB = Regex("""^JSB\|(\d{1,4})$""")

    /** `JS|序号|总片数|内容`，第四段是任意文本，所以只校验前三段 */
    private val JSG = Regex("""^JS\|(\d{1,4})\|(\d{1,4})\|""")

    /**
     * 分片大小取 [JsChunks.CHUNK]（4KB）：console 单条消息太长会被截。
     * 不再在这里写第二个 4000——两处硬编码迟早会漂，漂了就是「片数对不上、永远拼不齐」。
     */
    private val SEND_JS = """
        window.__vgSend=function(v){var s=(v===null||v===undefined)?'null':String(v);
        var CH=${JsChunks.CHUNK},n=Math.max(1,Math.ceil(s.length/CH));
        console.log('JSB|'+n);
        for(var i=0;i<n;i++){console.log('JS|'+i+'|'+n+'|'+s.slice(i*CH,(i+1)*CH));}};
        window.__vgDone=function(r){try{__vgSend(JSON.stringify(r===undefined?null:r))}catch(e){__vgSend(JSON.stringify({__error:'结果无法序列化: '+e}))}};
        window.__vgFail=function(e){var m=(e&&e.message)?e.message:String(e);__vgSend(JSON.stringify({__error:m}))};
    """.trimIndent()

    /**
     * 执行 [call] 并等结果。
     *
     * @param pageUrl 在该页面的 origin 里跑；一般给站点的首页或某个轻页面
     * @param script 脚本全文（定义 `VG` 之类对象），每次调用都会重新注入
     * @param call 要执行的表达式，如 `VG.search({keyword:'晴天',page:0,size:20})`；可返回 Promise
     * @param cookieHost 需要灌哪一份登录态，null 表示不灌
     * @return 脚本 JSON 化后的结论文本；失败/超时返回 null
     */
    suspend fun run(
        pageUrl: String,
        script: String,
        call: String,
        cookieHost: String? = null,
        mobileUa: Boolean = true,
        timeoutMs: Long = 30_000,
    ): String? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(
                    ctx,
                    if (mobileUa) HiddenShell.UA_ANDROID else HiddenShell.UA_DESKTOP,
                )
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var want = 0
                val parts = LinkedHashMap<Int, String>()
                val t0 = System.currentTimeMillis()

                fun finish(v: String?, why: String) {
                    if (done) return
                    done = true
                    YLog.i(LOG, "js 结束（$why）：${v?.length ?: 0} 字节，${System.currentTimeMillis() - t0}ms")
                    // 空回传单看「0 字节」分不清是脚本返回了空串、还是分片协议对不上，把协议状态一起打出来
                    if (v.isNullOrEmpty()) {
                        val have = (0 until want).filter { it in parts }
                        YLog.w(LOG, "回传为空：分片 want=$want 收到=${parts.size} 序号=$have")
                    }
                    if (v != null && v.trimStart().startsWith("{\"__error\"")) {
                        YLog.w(LOG, "脚本报错：${v.take(300)}")
                    }
                    if (cont.isActive) cont.resume(v)
                    HiddenShell.cleanup(web)
                }

                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        val s = m.message() ?: return true
                        JSB.find(s)?.let { hit ->
                            want = hit.groupValues[1].toIntOrNull() ?: 0
                            return true
                        }
                        val head = JSG.find(s) ?: return true
                        val seg = s.split('|', limit = 4)
                        if (seg.size == 4) {
                            val k = head.groupValues[1].toIntOrNull() ?: return true
                            val n = head.groupValues[2].toIntOrNull() ?: return true
                            // 有了声明之后只收声明范围内的序号，且总片数要对得上：
                            // 页面自己的 console.log 混进来时不该被当成一片结果
                            if (want > 0 && (k !in 0 until want || n != want)) return true
                            parts[k] = seg[3]
                            if (JsChunks.complete(want, parts)) {
                                // 序号 0 起。原先这里写的是 (1..want)，第一条就取不到，结果恒为空/缺头
                                JsChunks.join(want, parts)?.let { finish(it, "拿到结果") }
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
                    ): WebResourceResponse? = null

                    var injectedUrl: String? = null

                    override fun onPageFinished(view: WebView, url: String) {
                        if (done) return
                        // 同一次加载 onPageFinished 可能被触发两次（子框架、重定向），
                        // 重注入会把 want/parts 清掉、再跑一遍 search，两套分片混在一起。
                        if (injectedUrl == url) return
                        injectedUrl = url
                        parts.clear()
                        want = 0
                        val js = buildString {
                            append(SEND_JS).append('\n')
                            append(script).append('\n')
                            append("(function(){try{Promise.resolve(")
                            append(call)
                            append(").then(function(r){__vgDone(r)}).catch(function(e){__vgFail(e)})")
                            append("}catch(e){__vgFail(e)}})();")
                        }
                        // 回调拿到的 "null" 是**正常**的：注入的是一段异步 IIFE，同步返回 undefined。
                        // 真失败会由 __vgFail 或超时体现，这里记 W 只会制造假警报。
                        view.evaluateJavascript(js) { }
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: android.webkit.WebResourceError,
                    ) {
                        if (isHostNoise(request.url)) return
                        YLog.w(LOG, "页面错误 ${error.errorCode} ${error.description} ${request.url}")
                    }
                }

                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                cookieHost?.let { HiddenShell.injectCookies(it) }
                HiddenShell.attach(box, web)
                YLog.i(LOG, "打开 $pageUrl 后执行 $call")
                web.loadUrl(pageUrl)
            }
        } ?: run {
            YLog.w(LOG, "js 超时：${timeoutMs}ms 没拿到结果（$pageUrl）")
            null
        }
    }

    /**
     * 页面自己去探测宿主机的端口（127.0.0.1:35000 / localhost:50213 / local.adspower.net:50325
     * 这些是代理和指纹浏览器的服务端口），WebView 会继承系统代理设置，于是打一串
     * ERR_CONNECTION_REFUSED。跟取数完全无关，记下来只会淹没真错误。
     */
    private fun isHostNoise(url: android.net.Uri): Boolean {
        val h = url.host?.lowercase() ?: return false
        return h == "127.0.0.1" || h == "localhost" || h == "0.0.0.0" || h.endsWith("adspower.net")
    }
}
