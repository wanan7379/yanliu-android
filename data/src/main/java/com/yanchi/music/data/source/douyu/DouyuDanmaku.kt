package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveDanmaku
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * 斗鱼直播弹幕（WebSocket + STT 私有协议）。
 *
 * ## 协议（2026-12-30 在宿主真连验证，不是照抄文档）
 * - 连 `wss://danmuproxy.douyu.com:8506/`，**匿名即可**，不需要 Cookie、不需要 `auth`。
 * - 每条消息是「三头 + 正文」的小端帧：
 *   `[4B 长度][4B 长度][4B 类型=689][正文 + \0]`，长度字段 = 正文长度 + 8。
 * - 登录 `type@=loginreq/roomid@=<rid>/` → 服务端回 `type@=loginres/…`；
 *   再 `type@=joingroup/rid@=<rid>/gid@=-9999/`（gid=-9999 表示全站所有礼物/弹幕分组）。
 * - 45 秒内必须发 `type@=mrkl/` 心跳，否则被服务端掐线；服务端也会主动发
 *   `type@=pingreq/tick@=…`，收到就回一次 `mrkl` 最稳。
 * - 弹幕在 `type@=chatmsg`：`nn` 昵称 / `txt` 正文 / `uid` / `cst` 毫秒时间 / `level` 等级。
 *   实测样本：`type@=chatmsg/rid@=7719479/ct@=1/uid@=358881352/nn@=狠是强大22266/txt@=打野控龙 还是厉害/…`
 *
 * ## 字段转义
 * 正文里的 `/` 被服务端写成 `@S`、`@` 写成 `@A`，所以**必须**按 [unescape] 还原，
 * 否则「打野控龙/还是厉害」这种带斜杠的弹幕会被切成两半。
 *
 * 不做的事：礼物（`dgb`）、进房（`uenter`）、超级弹幕（`ssrc`）本轮都不画，
 * 只把 `chatmsg` 送给界面。
 */
internal object DouyuDanmaku {

    /** 连哪条线。8506 实测可用；备几条给重连时换线，避免一条线抽风就整个房间没弹幕 */
    private val HOSTS = listOf(
        "wss://danmuproxy.douyu.com:8506/",
        "wss://danmuproxy.douyu.com:8502/",
        "wss://danmuproxy.douyu.com:8504/",
    )

    private const val CLIENT_TYPE = 689

    /** 心跳：斗鱼 45 秒断线，这里留 5 秒余量 */
    private const val HEARTBEAT_MS = 40_000L

    /** 弹幕文本上限：斗鱼网页输入框 50 字，超了站方直接丢 */
    const val MAX_LEN = 50

    /** 一包最多带多少字节：超长正文按站点自己的分片上限截断，不让单条把连接撑爆 */
    private const val MAX_TEXT = 200

    fun flow(roomId: String): Flow<LiveDanmaku> = callbackFlow {
        val req = Request.Builder()
            .url(HOSTS[0])
            .header("User-Agent", DouyuStream.UA)
            .header("Origin", "https://www.douyu.com")
            .header("Referer", "https://www.douyu.com/$roomId")
            .build()

        var opened = false
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                webSocket.send(ByteString.of(*pack("type@=loginreq/roomid@=$roomId/")))
                webSocket.send(ByteString.of(*pack("type@=joingroup/rid@=$roomId/gid@=-9999/")))
                YLog.i("danmaku", "斗鱼弹幕 room=$roomId 连上 ${HOSTS[0]}，已发 loginreq + joingroup")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val list = runCatching { parse(bytes.toByteArray()) }.getOrElse { e ->
                    YLog.w("danmaku", "斗鱼弹幕解包失败 ${e.javaClass.simpleName} ${e.message}")
                    return
                }
                for (msg in list) {
                    when {
                        msg.startsWith("type@=loginres") -> {
                            val sessionId = field(msg, "sessionid")
                            val isLogin = field(msg, "username").isNotBlank()
                            YLog.i(
                                "danmaku",
                                "斗鱼弹幕 room=$roomId 进房成功 sessionid=$sessionId " +
                                    (if (isLogin) "已登录身份" else "游客身份"),
                            )
                        }
                        // 服务端主动 ping：必须回，漏回会被当成僵尸连接
                        msg.startsWith("type@=pingreq") -> webSocket.send(ByteString.of(*pack("type@=mrkl/")))
                        msg.startsWith("type@=chatmsg") -> {
                            val txt = unescape(field(msg, "txt"))
                            if (txt.isBlank()) continue
                            trySend(
                                LiveDanmaku(
                                    text = txt,
                                    user = unescape(field(msg, "nn")),
                                    at = field(msg, "cst").toLongOrNull() ?: System.currentTimeMillis(),
                                ),
                            )
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                YLog.w(
                    "danmaku",
                    "斗鱼弹幕 room=$roomId 断开：${t.javaClass.simpleName} ${t.message ?: ""}" +
                        if (response != null) "（HTTP ${response.code}）" else "",
                )
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                YLog.w("danmaku", "斗鱼弹幕 room=$roomId 服务端关闭 code=$code reason=$reason")
                close()
            }
        }
        val ws = Http.client.newWebSocket(req, listener)

        val beat = launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (opened) ws.send(ByteString.of(*pack("type@=mrkl/")))
            }
        }

        awaitClose {
            beat.cancel()
            runCatching { ws.close(1000, "bye") }
        }
    }

    // ---------- STT 编解码（纯函数，单测直接打） ----------

    /** 一帧：`[len+8][len+8][689][正文 \0]`，小端 */
    internal fun pack(text: String): ByteArray {
        val body = (text + "\u0000").toByteArray(Charsets.UTF_8)
        val len = body.size + 8
        val out = ByteArray(body.size + 12)
        writeLe32(out, 0, len)
        writeLe32(out, 4, len)
        writeLe32(out, 8, CLIENT_TYPE)
        body.copyInto(out, 12)
        return out
    }

    private fun writeLe32(buf: ByteArray, at: Int, v: Int) {
        buf[at] = (v and 0xff).toByte()
        buf[at + 1] = ((v ushr 8) and 0xff).toByte()
        buf[at + 2] = ((v ushr 16) and 0xff).toByte()
        buf[at + 3] = ((v ushr 24) and 0xff).toByte()
    }

    /** 一个二进制帧里可能塞了好几条消息，全解出来 */
    internal fun parse(buf: ByteArray): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i + 12 <= buf.size) {
            val len = readLe32(buf, i)
            val total = len + 4
            if (total <= 12 || i + total > buf.size) break
            // 正文在 [i+12, i+total)，尾部 \0 要去掉
            val end = (i + total).coerceAtMost(buf.size)
            val s = String(buf, i + 12, (end - i - 12).coerceAtLeast(0), Charsets.UTF_8)
                .trimEnd('\u0000')
            if (s.isNotEmpty()) out += s
            i += total
        }
        return out
    }

    private fun readLe32(buf: ByteArray, at: Int): Int =
        (buf[at].toInt() and 0xff) or
            ((buf[at + 1].toInt() and 0xff) shl 8) or
            ((buf[at + 2].toInt() and 0xff) shl 16) or
            ((buf[at + 3].toInt() and 0xff) shl 24)

    /**
     * `type@=chatmsg/rid@=1/nn@=某人/txt@=你好/` → 取 `txt` 得「你好」。
     *
     * 按 `/` 切段、每段按第一个 `@=` 切成 key/value：**正文里出现的 `@=` 已经被服务端转成 `@A=`**，
     * 所以不会把正文切断。
     */
    internal fun field(msg: String, key: String): String {
        val prefix = "$key@="
        for (seg in msg.split("/")) {
            if (seg.startsWith(prefix)) return seg.substring(prefix.length)
        }
        return ""
    }

    /** `@S`→`/`、`@A`→`@`。用哨兵换，避免 `@A` 先被替换成 `@` 又被二次处理 */
    internal fun unescape(s: String): String {
        if (s.indexOf('@') < 0) return s
        return s.replace("@A", "\u0000").replace("@S", "/").replace('\u0000', '@')
    }

    /** 发之前把正文里会被当成分隔符的字符转义回去（用户打的 `/` 和 `@`） */
    internal fun escape(s: String): String =
        s.replace("@", "@A").replace("/", "@S").take(MAX_TEXT)
}
