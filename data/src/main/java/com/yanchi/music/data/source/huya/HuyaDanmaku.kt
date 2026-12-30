package com.yanchi.music.data.source.huya

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveDanmaku
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * 虎牙直播弹幕的**帧解析**（只管解字节，不管连接）。
 *
 * ## 连接（2026-12-30 在宿主真连打通，纯 HTTP，不需要 WebView）
 *
 * 此前记的「WS 地址是 JS 现拼、只能靠 WebView 取 baseinfo」已被证伪，实际两条腿等效：
 *
 * 1. 房间页 HTML 明文里有 `"sFlvAntiCode":"wsSecret=…&wsTime=…&fm=…"`，`wsTime` 是十六进制 unix 秒。
 * 2. 连 `wss://wsapi.huya.com/?wsSecret=<wsSecret>&wsTime=<wsTime>&u=0&t=100&sv=2401090219&sdk_sid=<ms>&a=0`
 *    （Header 带 `Origin: https://www.huya.com` + 桌面 Chrome UA）。
 * 3. 发 `00 0c 00 00` 注册 → 服务端回 `0x0d` 地址应答（那台 44.x 地址不是弹幕通道，不用连）。
 * 4. 发 [LAUNCH] 帧（`wsLaunch` 应用层握手，**不含房号，可硬编**）。
 * 5. 发订阅 `live:<主播uid>`（cmd `0x10`）→ 回 `0x11` 订阅成功。
 *    **真人弹幕频道是 `live:<uid>`**；`chat:<uid>-caption-<32hex>` 那套是 AI 弹幕（`aibarrage`），
 *    `chat:` / `-barrage` / `-message` 全部回 `0x13` 订阅失败；`live:0` 能订上但推不来本房消息。
 * 6. 弹幕从 `0x16` 推下来，交给 [parse]。
 *
 * 实测解出的正文：`金州的游戏`、`布达拉广场`、`发福的香蕉树`、`一个游戏`、`扎达广场`。
 * 没有明面心跳帧，页面靠频繁建连；这里每 30 秒重发一次注册帧保活。
 *
 * ## 帧格式（2026-12-30 用宿主抓的 129 帧验证，不是抄文档）
 *
 * ```
 * [00][cmdType][1d][00][01][len BE 2B][payload len][7 字节固定尾 2c 36 00 4c 5c 66 00]
 * ```
 *
 * 总长 = len + 14。三条真帧交叉验证：
 * - 182 = 168 + 14（一条弹幕）
 * - 651 = 637 + 14（三条弹幕）
 * - 206 = 192 + 14（页面自己发的订阅请求）
 *
 * `cmdType` 22 (`0x16`) 是弹幕推送（`EWSCmdS2C_MsgPushReq`）。
 *
 * ## payload 长什么样
 *
 * Tars 编码，`tag0` 是 `live:<主播uid>`，往后是消息体。**但内层 LIST/STRUCT 用的长度字段
 * 和标准 Tars 不一样**（虎牙把 4 字节长度压成 2 字节，SIMPLE_LIST 的 4 字节压成 2 字节），
 * 严格按标准 Tars 去递归会在第三个字段就漂掉。
 *
 * 所以这里**不做全量递归**：只按一个在真实样本上反复成立的模式取正文 ——
 * 每条弹幕的正文都是「`0x16`（tag1 + STRING1）+ 1 字节长度 + 该长度的 UTF-8 串」，
 * 且紧跟其后就是发送者头像。四条真弹幕全部命中：
 *
 * | 帧 | 正文 | 头像跟在后面 |
 * |---|---|---|
 * | 651B | 星星爱啵啵 | 有 |
 * | 651B | 丰哥 | 有 |
 * | 651B | 猫脸逗逗 | 有 |
 * | 182B | 学则对古城 | 无（这间房那人没头像） |
 *
 * 第 4 条说明**不能靠「后面必须有头像」来确认**，只能靠 `0x16 + 长度 + 合法 UTF-8` 本身。
 * 反过来，只要这三条同时成立就不会误命中二进制块：长度 2..60、不含替换字符、不含控制字符、
 * 且不是 `live:` / `chat:` 这种频道标识。
 *
 * 不做的事：礼物（`R` 帧里的 `dgb`）、进房、贵族进场、超管提示本轮都不画，
 * 只把有正文的那些送给界面 —— 界面只有「谁说了什么」这一行能放。
 */
internal object HuyaDanmaku {

    /** 连接入口。wsSecret 腿（纯 HTTP）实测可用，不需要 baseinfo */
    private const val WS_URL = "wss://wsapi.huya.com/"

    /** 桌面 Chrome UA —— 与站点播放器一致的握手身份 */
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/138.0.0.0 Safari/537.36"

    /** 注册帧：连上先发这个，服务端回 0x0d 地址应答（顺带当保活） */
    private const val REGISTER_HEX = "000c0000"

    /**
     * `wsLaunch` 应用层握手，117 B，实测不含房号、跨房间通用（2026-12-30 抓自 660000 房）。
     * 串为 `webh5&0.1.0&websocket`；旧版是 `0.0.1` 且带 `h5_/<roomId>`，那版才绑房号。
     */
    private const val LAUNCH_HEX =
        "00031d0000680000006810032c3c40ff56066c61756e6368660877734c61756e63687d000043080001060474526571" +
            "1d0000360a0c16002615776562683526302e312e3026776562736f636b6574360c48555941265a4826323035" +
            "324a060016002600360046000b0b8c980ca80c2c36004c5c6600"

    /** cmdType = 22，弹幕推送 */
    private const val CMD_MSG = 0x16

    /** 帧头固定 5 字节 + 2 字节长度 + 7 字节尾 = 14 字节开销 */
    private const val OVERHEAD = 14

    /** 单条正文上限：虎牙输入框就是 60 字，超了说明这不是正文而是某段二进制碰巧像话 */
    private const val MAX_TEXT = 60

    /**
     * 解一个 WS 二进制帧（可能拼了好几帧，虎牙一个 message 里塞多条是常态）。
     * 解不出东西就返回空列表 —— 弹幕是锦上添花，解析失败不该影响连接。
     */
    fun parse(buf: ByteArray): List<LiveDanmaku> {
        val out = ArrayList<LiveDanmaku>()
        var i = 0
        while (i + OVERHEAD <= buf.size) {
            if (buf[i + 2] != 0x1d.toByte() || buf[i + 3] != 0.toByte() || buf[i + 4] != 0x01.toByte()) {
                // 不是这套帧（虎牙还有 Tars UniPacket 的心跳/响应走同一根连接），跳过这一帧
                val skip = nextFrame(buf, i)
                if (skip <= i) break else { i = skip; continue }
            }
            val len = ((buf[i + 5].toInt() and 0xff) shl 8) or (buf[i + 6].toInt() and 0xff)
            if (i + OVERHEAD + len > buf.size) break
            if (buf[i + 1].toInt() and 0xff == CMD_MSG) {
                out += texts(buf, i + 7, i + 7 + len)
            }
            i += OVERHEAD + len
        }
        return out
    }

    /** 非弹幕帧的步进：这些帧没有那 7 字节固定尾，长度在自己头部，尽量往前走一帧别卡死 */
    private fun nextFrame(buf: ByteArray, i: Int): Int {
        // 格式 A：`[4B 总长 LE][...]`，总长含自身 4 字节
        if (i + 4 <= buf.size) {
            val total = (buf[i].toInt() and 0xff) or
                ((buf[i + 1].toInt() and 0xff) shl 8) or
                ((buf[i + 2].toInt() and 0xff) shl 16) or
                ((buf[i + 3].toInt() and 0xff) shl 24)
            if (total in OVERHEAD..buf.size - i) return i + total
        }
        return i + 1
    }

    /**
     * 在 payload 里扫正文。见类头那四条样本：正文 = `0x16` + 长度 + UTF-8。
     */
    private fun texts(buf: ByteArray, from: Int, end: Int): List<LiveDanmaku> {
        val out = ArrayList<LiveDanmaku>()
        var i = from
        while (i + 1 < end) {
            if (buf[i] != 0x16.toByte()) { i++; continue }
            val n = buf[i + 1].toInt() and 0xff
            if (n < 1 || n > MAX_TEXT || i + 2 + n > end) { i++; continue }
            val s = String(buf, i + 2, n, Charsets.UTF_8)
            if (!looksLikeChat(s)) { i++; continue }
            out += LiveDanmaku(text = s)
            i += 2 + n
        }
        return out
    }

    /**
     * 是不是一句人话。三条同时成立才算：
     * 解码没出替换字符（说明这段本来就是合法 UTF-8，不是二进制碰巧）、没有控制字符、
     * 不是频道标识（`live:` / `chat:` 也是 `0x16` 开头的 STR，必须排掉）。
     */
    private fun looksLikeChat(s: String): Boolean {
        if (s.isBlank()) return false
        if (s.indexOf('\uFFFD') >= 0) return false
        for (c in s) if (c.code < 0x20 && c != '\t') return false
        if (s.startsWith("live:") || s.startsWith("chat:") || s.startsWith("HUYA")) return false
        if (s.startsWith("http")) return false
        return true
    }

    // ---------- 连接层（2026-12-30 宿主实连验证） ----------

    /** 房间页上取到的三样：签名、时间、主播 uid */
    private data class HyInfo(val secret: String, val time: String, val uid: String)

    /**
     * 一个房间的弹幕流。取不到 wsSecret / uid 就空转 —— 弹幕是锦上添花，不拖播放。
     */
    fun flow(roomId: String): Flow<LiveDanmaku> = flow {
        val info = fetch(roomId) ?: return@flow
        emitAll(connect(roomId, info))
    }

    /** 房间页 HTML → `sFlvAntiCode` 里的 wsSecret/wsTime + 主播 uid */
    private suspend fun fetch(roomId: String): HyInfo? = runCatching {
        val html = Http.call(
            "https://www.huya.com/$roomId",
            mapOf("User-Agent" to UA, "Referer" to "https://www.huya.com/"),
        ) { it.body.string() }
        val anti = Regex("\"sFlvAntiCode\"\\s*:\\s*\"([^\"]+)\"")
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
            ?: run {
                YLog.w("danmaku", "虎牙弹幕 room=$roomId 页面里没有 sFlvAntiCode")
                return null
            }
        val q = anti.split("&").mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
        }.toMap()
        val secret = q["wsSecret"] ?: run {
            YLog.w("danmaku", "虎牙弹幕 room=$roomId sFlvAntiCode 里没有 wsSecret")
            return null
        }
        val time = q["wsTime"] ?: run {
            YLog.w("danmaku", "虎牙弹幕 room=$roomId sFlvAntiCode 里没有 wsTime")
            return null
        }
        // 主播 uid：优先取与 profileRoom 同对象的那个，退而求其次取页面第一个
        val uid = Regex(
            "\"profileRoom\"\\s*:\\s*\"?" + roomId + "\"?[^}]{0,300}?\"uid\"\\s*:\\s*\"?(\\d+)",
        ).find(html)?.groupValues?.get(1)
            ?: Regex("\"uid\"\\s*:\\s*\"?(\\d{5,})").find(html)?.groupValues?.get(1)
            ?: run {
                YLog.w("danmaku", "虎牙弹幕 room=$roomId 页面里没找到主播 uid，订阅无处可指")
                return null
            }
        HyInfo(secret, time, uid)
    }.getOrElse { e ->
        YLog.w("danmaku", "虎牙弹幕 room=$roomId 取房间页失败：${e.javaClass.simpleName} ${e.message}")
        null
    }

    private fun connect(roomId: String, info: HyInfo): Flow<LiveDanmaku> = callbackFlow {
        val url = "$WS_URL?wsSecret=${info.secret}&wsTime=${info.time}" +
            "&u=0&t=100&sv=2401090219&sdk_sid=${System.currentTimeMillis()}&a=0"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Origin", "https://www.huya.com")
            .header("Referer", "https://www.huya.com/$roomId")
            .build()
        val register = hex(REGISTER_HEX)
        val launchFrame = hex(LAUNCH_HEX)
        val sub = subscribe("live:${info.uid}")

        var opened = false
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                webSocket.send(ByteString.of(*register))
                webSocket.send(ByteString.of(*launchFrame))
                webSocket.send(ByteString.of(*sub))
                YLog.i("danmaku", "虎牙弹幕 room=$roomId 连上，已发 注册 + launch + 订阅 live:${info.uid}")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val list = runCatching { parse(bytes.toByteArray()) }.getOrElse { e ->
                    YLog.w("danmaku", "虎牙弹幕解包失败 ${e.javaClass.simpleName} ${e.message}")
                    return
                }
                for (d in list) trySend(d)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                YLog.w(
                    "danmaku",
                    "虎牙弹幕 room=$roomId 断开：${t.javaClass.simpleName} ${t.message ?: ""}" +
                        if (response != null) "（HTTP ${response.code}）" else "",
                )
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                YLog.w("danmaku", "虎牙弹幕 room=$roomId 服务端关闭 code=$code reason=$reason")
                close()
            }
        }
        val ws = Http.client.newWebSocket(req, listener)

        // 没有明面心跳帧，每 30 秒重发一次注册帧当保活
        val beat = launch {
            while (isActive) {
                delay(30_000L)
                if (opened) ws.send(ByteString.of(*register))
            }
        }

        awaitClose {
            beat.cancel()
            runCatching { ws.close(1000, "bye") }
        }
    }

    /**
     * 订阅帧：`00 [cmd 0x10] 1d 00 00 [len] 09 00 01 06 00 <频道 UTF-8> 2c 36 00 4c 5c 66 00`。
     * 实测 `len = 12 + 频道字节数`（`live:1346609715` 15 字节 → 0x1b，`live:0` 6 字节 → 0x12）。
     */
    internal fun subscribe(channel: String): ByteArray {
        val ch = channel.toByteArray(Charsets.UTF_8)
        val out = ByteArray(6 + 5 + ch.size + 7)
        out[0] = 0
        out[1] = 0x10
        out[2] = 0x1d
        out[3] = 0
        out[4] = 0
        out[5] = (12 + ch.size).toByte()
        out[6] = 0x09
        out[7] = 0
        out[8] = 0x01
        out[9] = 0x06
        out[10] = 0
        ch.copyInto(out, 11)
        val tail = byteArrayOf(0x2c, 0x36, 0x00, 0x4c, 0x5c, 0x66, 0x00)
        tail.copyInto(out, 11 + ch.size)
        return out
    }

    /** hex 字符串 → 字节（只认 0-9a-fA-F，别的一律忽略，方便把长常量折行写） */
    internal fun hex(s: String): ByteArray {
        val t = s.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val out = ByteArray(t.length / 2)
        for (i in out.indices) out[i] = t.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}
