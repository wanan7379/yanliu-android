package com.yanchi.music.data.source.douyu

import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.DanmakuSendResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import kotlin.coroutines.resume

/**
 * 斗鱼**发弹幕**。
 *
 * ## 为什么不在 [DouyuDanmaku] 里加一个 send
 *
 * 收弹幕和发弹幕在斗鱼是**两个不同的服务器**（这是本轮最大的坑，翻了才知道）：
 * - 收：`wss://danmuproxy.douyu.com:8506/`，匿名连、`loginreq`+`joingroup` 之后就只往下推。
 *   往这条连接发 `type@=chatmessage` 是**静默丢弃**——帧拼得再对也没人理（踩过整整两轮）。
 * - 发：`wss://wsproxy.douyu.com:<6671..6675>/`，端口每次会话不同，必须先 `loginreq` 带
 *   `launch` 一整套凭据（`ltkid`/`stk`/`jwt`/`devid`/`vk`），通了之后才认 `type@=chatmessage`。
 *
 * ## 凭据从哪来（关键结论：`vk` 算不出来，只能由页面现造）
 *
 * `loginreq` 里 `jwt` 直接等于 cookie `dmjwt_token`（`common_*.js` 里
 * `jwt:this.cookie.get("dmjwt_token")` 就是证据），`ltkid`/`stk` 也都在 cookie 里。
 * 但 **`vk`（32 位 hex）每会话都不同**，且它不是任何一个 cookie 值的 md5、也不是两两拼接的 md5
 * （单值、双值、加 `rt`、各种分隔符全试过，2026-12-30 实算无解），HTTP 侧也没哪个接口下发它
 * ——所以纯 HTTP 拼不出登录帧。
 *
 * 反过来，**页面自己发出的那条 `loginreq` 原字节复放到另一个连接上是能登录成功的**
 * （实测：同一个 `vk` 拿去连 6672/6675/6671 全部 `loginres` 通过，服务端随即推历史弹幕）。
 * 因此这里的做法是：开一个隐藏 WebView 进房间页 → hook `WebSocket.prototype.send` 截下
 * 页面自己的 `loginreq` 正文 → 拿它去原生 WS 登录。**不猜 `vk`，直接用它算好的。**
 *
 * ## 已验证到什么程度
 *
 * 2026-12-30 在宿主上用同一套字节（真登录帧 + `chatmessage`）实发 `abc123` 到 `www.douyu.com/171717`，
 * 服务端回 `type@=chatres/cd@=1/len@=50/res@=391/uid@=987089132/nn@=用户1399225653/txt@=abc123/…`
 * —— `cd@=1` 且回显正文一致，即**真的进了房间**。去掉 `vk` 再发立刻回
 * `type@=error/code@=401000206/`，证明 `vk` 是必需项而不是可有可无的装饰。
 *
 * 未验证的部分写在 [chatPayload] 的注释里（正文转义只在纯 ASCII 实测过）。
 */
internal object DouyuChat {

    private const val BASE = "https://www.douyu.com"

    /** 网关：拿当前会话可用的 `wss` 端口池（不带票据，票据在 `loginreq` 里） */
    private const val GATEWAY = "$BASE/lapi/live/gateway/web/%s?isH5=1"

    /** 网关拿不到就用这份兜底：本轮实测见过 6671/6672/6673/6675 都活着 */
    private val PORT_FALLBACK = listOf(6675, 6672, 6671, 6673, 6674)

    /** 截下来的登录帧复用多久。`vk` 会话级，给 15 分钟余量，过期了会自己重截一次 */
    private const val TTL_MS = 15 * 60_000L

    /** 单次连接登录+发送的等待上限 */
    private const val ATTEMPT_MS = 12_000L

    /** 页面侧最多等多久把 `loginreq` 截下来（页面建聊天连接通常 3~8 秒） */
    private const val CAPTURE_MS = 30_000L

    private var cachedLogin: String? = null
    private var cachedAt = 0L

    /**
     * 发一条。`roomId` 是**对外房号**（`171717`），内部 rid 从登录帧里带出来，不用另外查。
     *
     * 失败约定跟别的源一致：不抛，把站点 `code` 翻成人话。
     */
    suspend fun send(roomId: String, text: String): DanmakuSendResult {
        if (roomId.isBlank()) return DanmakuSendResult.Failed("房间号为空")
        val body = text.trim()
        if (body.isBlank()) return DanmakuSendResult.Failed("先写点什么再发")

        var login = loginPayload(roomId, force = false)
        if (login.isNullOrBlank()) {
            return DanmakuSendResult.Failed("没拿到斗鱼发送凭据：先在斗鱼页面登录，再回来看输入条")
        }

        var last = "连不上斗鱼的发送服务器（wsproxy）"
        // 先按缓存帧发；auth 失败说明 vk 过期，重截一次再来，仍失败就把 code 报给用户
        repeat(2) { round ->
            val sender = field(login!!, "username")
            val devid = field(login, "devid")
            if (sender.isBlank() || devid.isBlank()) {
                last = "斗鱼登录帧里缺 sender/devid，无法发送"
                return DanmakuSendResult.Failed(last)
            }
            val ports = portsOf(field(login, "roomid"))
            for (port in ports) {
                when (val r = attempt(port, login!!, chatPayload(body, sender, devid, nowSec(), nowMs()))) {
                    is DanmakuSendResult.Ok -> {
                        YLog.i("douyu", "发弹幕成功 rid=$roomId port=$port 「${body.take(20)}」")
                        return DanmakuSendResult.Ok
                    }
                    is DanmakuSendResult.Failed -> {
                        last = r.message
                        YLog.w("douyu", "发弹幕失败 rid=$roomId port=$port -> ${r.message}")
                        // 凭据类错误换端口没用，直接进重截那一轮
                        if (r.message.contains("登录态", ignoreCase = false)) break
                    }
                    DanmakuSendResult.Unsupported -> Unit
                }
            }
            if (round == 0) {
                YLog.i("douyu", "发弹幕凭据可能过期，重截一次页面登录帧")
                login = loginPayload(roomId, force = true)
                if (login.isNullOrBlank()) return DanmakuSendResult.Failed("登录帧过期了，重新截也拿不到：去斗鱼页面确认已登录")
            }
        }
        return DanmakuSendResult.Failed(last)
    }

    // ---------- 连接 ----------

    /**
     * 一条连接走完「登录 → 发 → 等回执」。**登录帧和弹幕帧可以连着发**
     * （实测：两帧先后写入，服务端照样 `chatres`），省掉一次往返。
     */
    private suspend fun attempt(port: Int, login: String, msg: String): DanmakuSendResult {
        val req = Request.Builder()
            .url("wss://wsproxy.douyu.com:$port/")
            .header("Origin", BASE)
            .header("User-Agent", DouyuStream.UA)
            .build()
        val want = field(msg, "content")
        return withTimeoutOrNull(ATTEMPT_MS) {
            suspendCancellableCoroutine { cont ->
                var done = false
                fun finish(r: DanmakuSendResult) {
                    if (done) return
                    done = true
                    if (cont.isActive) cont.resume(r)
                }
                val listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(ByteString.of(*DouyuDanmaku.pack(login)))
                        webSocket.send(ByteString.of(*DouyuDanmaku.pack(msg)))
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        val t = runCatching { frameText(bytes.toByteArray()) }.getOrNull() ?: return
                        when (val k = classify(t, want)) {
                            is Reply.Echo -> finish(if (k.ok) DanmakuSendResult.Ok else DanmakuSendResult.Failed(k.why))
                            is Reply.Error -> finish(DanmakuSendResult.Failed(k.human))
                            Reply.Ignore -> Unit
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        YLog.w("douyu", "wsproxy:$port 失败 ${t.message} ${response?.code ?: ""}")
                        finish(DanmakuSendResult.Failed("连不上斗鱼发送服务器（wsproxy:$port）"))
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        finish(DanmakuSendResult.Failed("斗鱼发送连接被关闭（$code $reason）"))
                    }
                }
                val ws = Http.client.newWebSocket(req, listener)
                cont.invokeOnCancellation { runCatching { ws.close(1000, "bye") } }
            }
        } ?: DanmakuSendResult.Failed("斗鱼发送超时（${ATTEMPT_MS / 1000}s 没有回执）")
    }

    /** 一条 STT 帧 → 正文。帧头 12 字节（三头），正文以 `\0` 结尾 */
    internal fun frameText(buf: ByteArray): String {
        if (buf.size <= 12) return ""
        return String(buf, 12, buf.size - 12, Charsets.UTF_8).trimEnd('\u0000')
    }

    // ---------- 回执判读 ----------

    internal sealed interface Reply {
        /** `chatres`：我们自己那条的回执。[ok] false 时 [why] 是人话原因 */
        data class Echo(val ok: Boolean, val why: String) : Reply
        data class Error(val human: String) : Reply
        data object Ignore : Reply
    }

    /**
     * 判读一帧。实测两种回包：
     * - 成功：`type@=chatres/cd@=1/len@=50/res@=391/uid@=987089132/nn@=…/txt@=abc123/cid@=…/`
     * - 失败：`type@=error/code@=401000206/`（`vk` 不对或登录态失效）、
     *   `type@=error/code@=51/`（发太快，服务端限流）
     *
     * `chatres` 里 `txt` 是回显正文，**必须对上我们发的这条**才算数：
     * 房间里别人发弹幕不会有 `chatres`（那是 `chatmsg`），但保险起见仍比一次。
     */
    internal fun classify(frame: String, want: String): Reply {
        val type = field(frame, "type")
        if (type == "error") {
            val code = field(frame, "code")
            return Reply.Error(
                when (code) {
                    "401000206" -> "斗鱼登录态失效（vk 校验没过），去斗鱼页面重新登录"
                    "51" -> "发得太快了，斗鱼要求间隔，过几秒再发"
                    "" -> "斗鱼拒绝了这条弹幕（没有给 code）"
                    else -> "斗鱼拒绝了这条弹幕（code=$code）"
                }
            )
        }
        if (type != "chatres") return Reply.Ignore
        val cd = field(frame, "cd")
        val echoed = DouyuDanmaku.unescape(field(frame, "txt"))
        if (want.isNotBlank() && echoed != DouyuDanmaku.unescape(want)) return Reply.Ignore
        return if (cd == "1") Reply.Echo(true, "") else Reply.Echo(false, "斗鱼回执 cd=$cd，没发出去")
    }

    // ---------- 帧构造（纯函数，单测直接打） ----------

    /**
     * 发送帧。字段顺序照抄真帧（2026-12-30 抓的 186 B 那条）：
     * `type@=chatmessage/pe@=0/content@=…/col@=0/dy@=<devid>/sender@=<acf_uid>/ifs@=0/nc@=0/dat@=0/rev@=0/tts@=<秒>/admzq@=0/cst@=<毫秒>/`
     *
     * [tts]/[cst] 是**发送时刻**，服务端会拿它做排序，写死会被当成旧消息丢掉。
     *
     * 转义：正文里的 `/` → `@S`、`@` → `@A`，这是接收端还原用的口径（见 [DouyuDanmaku.unescape]），
     * 发送方向按对称处理。**只有纯 ASCII 正文经过实发验证**（`abc123`），带斜杠/at 的正文
     * 是照口径推的，真机上第一次发带 `/` 的句子时要看一眼回执对不对。
     */
    internal fun chatPayload(text: String, sender: String, devid: String, sec: Long, ms: Long): String {
        val esc = text.replace("@", "@A").replace("/", "@S")
        return "type@=chatmessage/pe@=0/content@=$esc/col@=0/dy@=$devid/sender@=$sender" +
            "/ifs@=0/nc@=0/dat@=0/rev@=0/tts@=$sec/admzq@=0/cst@=$ms/"
    }

    /** 取一个 `k@=v/` 字段。斗鱼 STT 的字段名不会互相前缀包含，直接按 `/` 切就够了 */
    internal fun field(payload: String, key: String): String {
        val hit = payload.split('/').firstOrNull { it.startsWith("$key@=") } ?: return ""
        return hit.removePrefix("$key@=")
    }

    /** 网关回包 → 端口池。`{"error":0,"data":{"wss":[{"domain":"wsproxy.douyu.com","port":6671},…]}}` */
    internal fun parsePorts(body: String): List<Int> = runCatching {
        val data = AppJson.parseToJsonElement(body).jsonObject["data"] as? JsonObject ?: return emptyList()
        val arr = data["wss"] as? JsonArray ?: return emptyList()
        arr.mapNotNull { el -> (el as? JsonObject)?.get("port")?.let { (it as? JsonPrimitive)?.intOrNull } }
            .distinct()
    }.getOrElse { emptyList() }

    private suspend fun portsOf(internalRid: String): List<Int> {
        if (internalRid.isNotBlank()) {
            val body = runCatching {
                Http.call(GATEWAY.format(internalRid)) { it.body.string() }
            }.getOrNull()
            val got = body?.let { parsePorts(it) }.orEmpty()
            if (got.isNotEmpty()) return got
        }
        return PORT_FALLBACK
    }

    // ---------- 页面侧截登录帧 ----------

    private suspend fun loginPayload(roomId: String, force: Boolean): String? {
        val now = System.currentTimeMillis()
        if (!force) {
            cachedLogin?.let { if (now - cachedAt < TTL_MS) return it }
        }
        val got = capture(roomId) ?: return null
        cachedLogin = got
        cachedAt = System.currentTimeMillis()
        return got
    }

    /**
     * 开隐藏 WebView 进房间，hook 住 `WebSocket` 把页面自己的 `loginreq` 截下来。
     *
     * 注入时机是重点：页面建聊天连接通常在 DOMContentLoaded 之后几秒，所以
     * `onPageStarted` 就先注入一次（此时页面脚本还没跑），`onPageFinished` 再补一次兜底。
     * 之后每 600ms 轮询 `window.__dyLogin`，拿到就撤 WebView。
     */
    private suspend fun capture(roomId: String): String? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(CAPTURE_MS) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_DESKTOP)
                var done = false
                var polls = 0
                fun finish(v: String?) {
                    if (done) return
                    done = true
                    if (v.isNullOrBlank()) YLog.w("douyu", "没截到登录帧 rid=$roomId（页面没建聊天连接或未登录）")
                    else YLog.i("douyu", "截到登录帧 rid=$roomId ${v.length}B")
                    if (cont.isActive) cont.resume(if (v.isNullOrBlank()) null else v)
                    HiddenShell.cleanup(web)
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        view.evaluateJavascript(HOOK_JS, null)
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript(HOOK_JS, null)
                    }
                }
                HiddenShell.injectCookies(HOST_NAME)
                HiddenShell.attach(box, web)
                web.loadUrl("$BASE/$roomId")

                val tick = object : Runnable {
                    override fun run() {
                        if (done) return
                        web.evaluateJavascript("(window.__dyLogin||'')") { raw ->
                            val s = unquote(raw)
                            if (s.contains("loginreq")) finish(s)
                            else if (++polls < CAPTURE_MS / 600) HiddenShell.main.postDelayed(this, 600)
                            else finish(null)
                        }
                    }
                }
                HiddenShell.main.postDelayed(tick, 900)
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
            }
        }
    }

    /** `evaluateJavascript` 回的是 JSON 字面量，去掉首尾引号与转义 */
    internal fun unquote(raw: String?): String {
        val s = (raw ?: "").trim()
        if (s.isEmpty() || s == "null" || s == "undefined") return ""
        if (s.length < 2 || !s.startsWith("\"")) return s
        return runCatching {
            AppJson.parseToJsonElement(s).let { (it as? JsonPrimitive)?.contentOrNull ?: "" }
        }.getOrElse { s.trim('"') }
    }

    private const val HOST_NAME = "www.douyu.com"

    /**
     * hook `WebSocket` 的 send：只认含 `loginreq` 的那一条，且只留第一条（重连会再发，`vk` 一样）。
     * 正文可能是 string 也可能是 ArrayBuffer，两种都解。
     */
    private val HOOK_JS = """
(function(){
  if(window.__dyHooked) return 'already';
  window.__dyHooked = 1; window.__dyLogin = '';
  var W = window.WebSocket;
  function H(u, p){
    var ws = p === undefined ? new W(u) : new W(u, p);
    var s = ws.send;
    ws.send = function(d){
      try{
        var t = (typeof d === 'string') ? d : new TextDecoder('utf-8').decode(new Uint8Array(d));
        if(!window.__dyLogin && t.indexOf('loginreq') >= 0) window.__dyLogin = t;
      }catch(e){}
      return s.apply(ws, arguments);
    };
    return ws;
  }
  H.prototype = W.prototype; H.CONNECTING = 0; H.OPEN = 1; H.CLOSING = 2; H.CLOSED = 3;
  window.WebSocket = H;
  return 'ok';
})()
    """.trimIndent()

    private fun nowSec(): Long = System.currentTimeMillis() / 1000
    private fun nowMs(): Long = System.currentTimeMillis()
}
