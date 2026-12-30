package com.yanchi.music.data.source.huya

import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.DanmakuSendResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.resume

/**
 * 虎牙**发弹幕**：让页面自己发，我们只负责填字和点按钮。
 *
 * ## 为什么不自己拼 Tars 包（这轮把结论钉死）
 *
 * 虎牙发送是 WS 上的 Tars RPC（`liveui/sendMessage`，cmd `0x03`），包里嵌着整条 cookie。
 * `Taf.Wup` 的编码器**在页面上是可达的**（`window.Taf.Wup.prototype` 上
 * `setServant/setFunc/writeInt64/writeString/writeStruct/encode` 全在），但真正入口
 * （`taf/fetch.ts` 里的模块内闭包 `Z.send`）不挂 window，`hyTafNetWork.sendWup/sendWupWeb`
 * 被程序化调用时**一帧都不发**、回调也不回。也就是说：自己拼包要么重写一整套 JCE 编码器，
 * 要么去逆闭包，成本都不对。
 *
 * ## 实测成立的路（2026-12-30 宿主实发两次）
 *
 * 1. 页面上真实点 `#pub_msg_input` + `#msg_send_bt` → `wsapi.huya.com` 发出 2610 B 的
 *    `liveui/sendMessage` 帧，正文 `hyzk123` 落在偏移 2459（帧长随正文长度线性变化，
 *    `abc123` 时 2609 B）。
 * 2. **页面内合成事件同样发得出去**：`el.value = 文本` + `dispatchEvent('input')` + 点按钮，
 *    照样抓到 2610 B 帧。所以 App 里不需要模拟真手指，注入 JS 就够。
 *
 * 因此这里只做三件事：开隐藏 WebView 进房间（已注入登录 cookie）→ 注入 JS 填字点按 →
 * **用 WS send 钩子判定「那一帧真的带我的正文出去了」**。判定通过才算成功，
 * 不然界面会骗人说发出去了。
 *
 * 不做的事：不解析 tRsp（回执字段没实测过）、不猜失败原因。发不出去就给「页面没接受这条」
 * 这种能对得上事实的话，理由写在日志里。
 */
internal object HuyaChat {

    private const val BASE = "https://www.huya.com"

    /** 整轮等待上限：进房 + 找输入框 + 点 + 等帧，实测 20s 内够 */
    private const val TIMEOUT_MS = 35_000L

    suspend fun send(roomId: String, text: String): DanmakuSendResult =
        withContext(Dispatchers.Main) {
            if (roomId.isBlank()) return@withContext DanmakuSendResult.Failed("房间号为空")
            val body = text.trim()
            if (body.isBlank()) return@withContext DanmakuSendResult.Failed("先写点什么再发")
            val box = HiddenShell.host()
            val ctx = box.context.applicationContext
            // 显式指定类型：不然 `?:` 的兜底（Failed）会把整支协程推成 Failed 型
            withTimeoutOrNull<DanmakuSendResult>(TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_DESKTOP)
                    var done = false
                    fun finish(r: DanmakuSendResult) {
                        if (done) return
                        done = true
                        val desc = when (r) {
                            is DanmakuSendResult.Ok -> "OK"
                            is DanmakuSendResult.Failed -> r.message
                            else -> "不支持的源"
                        }
                        YLog.i("huya", "发弹幕 rid=$roomId -> $desc")
                        if (cont.isActive) cont.resume(r)
                        HiddenShell.cleanup(web)
                    }
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            val s = m.message() ?: return true
                            if (s.startsWith("HY|")) {
                                val v = verdict(s.removePrefix("HY|"))
                                if (v != null) finish(v)
                            }
                            return true
                        }
                    }
                    web.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            // 页面自己会异步建聊天连接，钩子要在 1.2s 内先装上
                            view.evaluateJavascript(script(body), null)
                        }
                    }
                    HiddenShell.injectCookies("www.huya.com")
                    HiddenShell.attach(box, web)
                    web.loadUrl("$BASE/$roomId")
                    cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                }
            } ?: DanmakuSendResult.Failed("虎牙发送超时：页面没在 ${TIMEOUT_MS / 1000}s 内接受这条")
        }

    /**
     * 页面侧：装 WS send 钩子 → 等输入框 → 填字 → 点发送 → 等 1.6s 看帧有没有带正文出去。
     *
     * 判据只认「帧里真的出现了我的正文」：输入框被清空、页面弹 toast 都不算，
     * 这些在斗鱼上都被骗过一次（那是发错服务器的典型表现）。
     */
    internal fun script(text: String): String {
        // JSON 字面量注入：正文里的引号/反斜杠/换行交给序列化器处理，别手拼
        val lit = JsonPrimitive(text).toString()
        return """
(function(){
  if(window.__hySending) return 'busy';
  window.__hySending = 1;
  var m = $lit;
  window.__hyWant = m; window.__hySent = '';
  if(!window.__hyHooked){
    window.__hyHooked = 1;
    var W = window.WebSocket;
    function H(u, p){
      var ws = p === undefined ? new W(u) : new W(u, p);
      var s = ws.send;
      ws.send = function(d){
        try{
          var t = (typeof d === 'string') ? d : new TextDecoder('utf-8').decode(new Uint8Array(d));
          if(window.__hyWant && t.indexOf(window.__hyWant) >= 0) window.__hySent = t;
        }catch(e){}
        return s.apply(ws, arguments);
      };
      return ws;
    }
    H.prototype = W.prototype; H.CONNECTING = 0; H.OPEN = 1; H.CLOSING = 2; H.CLOSED = 3;
    window.WebSocket = H;
  }
  function log(s){ console.log('HY|' + s); }
  var n = 0;
  (function tick(){
    var el = document.querySelector('#pub_msg_input');
    var bt = document.querySelector('#msg_send_bt');
    if(!el || !bt){
      if(++n > 45){ log('FAIL 没找到输入框/发送按钮（页面没加载完或未登录）'); return; }
      setTimeout(tick, 400); return;
    }
    try{ el.focus(); }catch(e){}
    var d = Object.getOwnPropertyDescriptor(el.__proto__, 'value');
    if(d && d.set){ d.set.call(el, m); } else { el.value = m; }
    el.dispatchEvent(new Event('input', {bubbles:true}));
    el.dispatchEvent(new Event('change', {bubbles:true}));
    bt.dispatchEvent(new MouseEvent('mousedown', {bubbles:true}));
    bt.dispatchEvent(new MouseEvent('mouseup', {bubbles:true}));
    bt.click();
    setTimeout(function(){
      if(window.__hySent){ log('OK'); }
      else if(String(el.value) === m){ log('FAIL 输入框填上了但发送帧没出去（页面拦了或聊天没连上）'); }
      else { log('FAIL 页面没有把这条发出去（输入框被清空但没抓到帧）'); }
    }, 1600);
  })();
})()
        """.trimIndent()
    }

    /** 控制台回话 → 结果。`null` = 还没到结论（中间态） */
    internal fun verdict(msg: String): DanmakuSendResult? = when {
        msg.startsWith("OK") -> DanmakuSendResult.Ok
        msg.startsWith("FAIL") -> DanmakuSendResult.Failed(msg.removePrefix("FAIL").trim())
        else -> null
    }
}
