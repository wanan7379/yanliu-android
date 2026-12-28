package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveDanmaku
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * B 站直播弹幕（WebSocket 长连接）。
 *
 * **整条链 2026-12-28 在宿主机用真请求验过一遍**（不是抄文档）：
 *
 * 1. `xlive/web-room/v1/index/getDanmuInfo?id=&type=0` —— **要 wbi 签名**。
 *    裸打是 `code:-352`（风控），签名后 `code:0`，回 `data.token` + `data.host_list[]`。
 * 2. 连 `wss://{host_list[i]}/sub`，发认证包（op=7）；
 *    带 `key=token` 才认，不带直接断连接（实测 `Connection to remote host was lost`）。
 *    认证成功回 `op=8` + `{"code":0}`。
 * 3. 请求 `protover=2` 时服务端回 **zlib** 压缩（`java.util.zip.Inflater` 就能解，
 *    不用引 brotli —— `protover=3` 才是 brotli）。实测 zlib 解压后能解出正常 JSON 包。
 * 4. 弹幕在 `cmd` 以 `DANMU_MSG` 开头的包里：
 *    `info[0][4]` = 毫秒时间戳，`info[1]` = 文本，`info[2][0]` = uid，`info[2][1]` = 用户名。
 *    实测样本：`info[1]="Aurora111出手真阔气，人气票收到啦"` `info[2][1]="和词共振"` `info[0][4]=1798465042558`。
 * 5. 30 秒内没有 op=2 心跳连接会被服务端掐掉，所以这里自己发。
 *
 * 不做的事：
 * - **不解析 `gethistory` 历史弹幕**（进房首屏那几条）：未登录态它回 `code:0` 但列表是空的，
 *   我这台机器上没有登录态，字段长什么样**没法验证**。没验证的字段不往解析里写，先只做实时。
 * - 不处理礼物/上舰那类 `SEND_GIFT`：本轮只做弹幕，别的消息留着以后按需加。
 */
internal object BilibiliDanmaku {

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 心跳间隔：B 站 30 秒不心跳就断，这里比它短一点 */
    private const val HEARTBEAT_MS = 25_000L

    /** 一个房间的接入口。两个字段都是服务端当次下发的，不能缓存 */
    private class Endpoint(val host: String, val token: String)

    fun flow(roomId: String): Flow<LiveDanmaku> = callbackFlow {
        val ep = endpoint(roomId)
        if (ep == null) {
            YLog.w("danmaku", "B站弹幕 room=$roomId：没拿到通道地址（getDanmuInfo 失败），这个房间先没有弹幕")
            close()
            return@callbackFlow
        }
        val req = Request.Builder()
            .url("wss://${ep.host}/sub")
            .header("User-Agent", UA)
            .header("Origin", "https://live.bilibili.com")
            .header("Referer", "https://live.bilibili.com/$roomId")
            .build()

        var opened = false
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                // op=7 认证。uid 填 0 = 游客身份收流（实测够用，不需要登录态）
                val auth = """{"uid":0,"roomid":$roomId,"protover":2,"platform":"web","type":2,"key":"${ep.token}"}"""
                webSocket.send(ByteString.of(*packet(7, auth.toByteArray())))
                YLog.i("danmaku", "B站弹幕 room=$roomId 连上 ${ep.host}，已发认证")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                runCatching { parse(bytes.toByteArray()) }
                    .onSuccess { list -> list.forEach { trySend(it) } }
                    .onFailure { YLog.w("danmaku", "B站弹幕解包失败 ${it.javaClass.simpleName} ${it.message}") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                YLog.w("danmaku", "B站弹幕 room=$roomId 断开：${t.javaClass.simpleName} ${t.message}")
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close()
            }
        }
        val ws = Http.client.newWebSocket(req, listener)

        val beat = launch {
            // 认证包发完才开始心跳；第一次等一个间隔再发，别和认证抢
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (opened) ws.send(ByteString.of(*packet(2, ByteArray(0))))
            }
        }

        awaitClose {
            beat.cancel()
            runCatching { ws.close(1000, "bye") }
        }
    }.retryWhen { cause, attempt ->
        // 掉线自愈：前 3 次退避重连，之后放弃。弹幕是锦上添花，不能因为它一直重连把手机拖热
        if (attempt < 3) {
            YLog.i("danmaku", "B站弹幕重连第 ${attempt + 1} 次（${cause.javaClass.simpleName}）")
            delay(2_000L * (attempt + 1))
            true
        } else {
            false
        }
    }

    /**
     * 拿通道地址：`getDanmuInfo` 要 wbi 签名（未签名是 -352），签名这事交给 `WbiSign`，
     * 和评论/空间那几处用同一份实现。
     */
    private suspend fun endpoint(roomId: String): Endpoint? {
        val headers = mapOf("User-Agent" to UA, "Referer" to "https://live.bilibili.com/$roomId")
        val key = runCatching { WbiSign.key(headers) }.getOrNull()
        val query = WbiSign.signQuery(mapOf("id" to roomId, "type" to "0"), key)
        val url = "https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuInfo?$query"
        val body = runCatching {
            // raw = true：这一族要的是服务器真实回包，不要 Http 那层给的兜底文本
            Http.call(url, headers, raw = true) { r -> r.body.string() }
        }.getOrNull()
        if (body.isNullOrBlank()) {
            YLog.w("danmaku", "B站弹幕 getDanmuInfo 空回包 room=$roomId（wbi ${if (key == null) "没取到" else "已带"}）")
            return null
        }
        val obj = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
        val code = obj?.get("code")?.jsonPrimitive?.intOrNull
        if (code != 0) {
            YLog.w(
                "danmaku",
                "B站弹幕 getDanmuInfo code=$code room=$roomId " +
                    "（${obj?.get("message")?.jsonPrimitive?.contentOrNull ?: "-"}）" +
                    if (key == null) " wbi 没取到" else "",
            )
            return null
        }
        val data = obj["data"]?.jsonObject ?: return null
        val token = data["token"]?.jsonPrimitive?.contentOrNull ?: return null
        val host = (data["host_list"] as? JsonArray)
            ?.mapNotNull { it.jsonObject["host"]?.jsonPrimitive?.contentOrNull }
            ?.firstOrNull { it.isNotBlank() }
            ?: "broadcastlv.chat.bilibili.com"
        YLog.i("danmaku", "B站弹幕 room=$roomId 通道 ${host}（token ${token.length} 字符）")
        return Endpoint(host, token)
    }

    /** 16 字节头 + body。ver 固定 1（JSON），op 决定这是认证(7)/心跳(2) */
    private fun packet(op: Int, body: ByteArray): ByteArray {
        val len = 16 + body.size
        val out = ByteArray(len)
        putInt(out, 0, len)
        putShort(out, 4, 16)
        putShort(out, 6, 1)
        putInt(out, 8, op)
        putInt(out, 12, 1)
        body.copyInto(out, 16)
        return out
    }

    private fun putInt(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    private fun putShort(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 8).toByte()
        b[at + 1] = v.toByte()
    }

    private fun getInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun getShort(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    /** 拆一整帧：可能一个 TCP 包里塞了好几个包，要循环拆 */
    private fun parse(frame: ByteArray): List<LiveDanmaku> {
        val out = ArrayList<LiveDanmaku>(8)
        var p = 0
        while (p + 16 <= frame.size) {
            val len = getInt(frame, p)
            if (len < 16 || p + len > frame.size) break
            val ver = getShort(frame, p + 6)
            val op = getInt(frame, p + 8)
            val body = frame.copyOfRange(p + 16, p + len)
            p += len
            if (op != 5) continue
            val plain = when (ver) {
                2 -> inflate(body) ?: continue
                // 3 = brotli。我们请求的是 protover=2，正常收不到；真收到就跳过，不硬解
                else -> body
            }
            // 解压后的内容**还是包**，同样的头，要再拆一层
            var q = 0
            while (q + 16 <= plain.size) {
                val l2 = getInt(plain, q)
                if (l2 < 16 || q + l2 > plain.size) break
                val o2 = getInt(plain, q + 8)
                val txt = plain.copyOfRange(q + 16, q + l2)
                q += l2
                if (o2 != 5) continue
                danmakuOf(txt)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun inflate(body: ByteArray): ByteArray? = runCatching {
        val inf = Inflater()
        inf.setInput(body)
        val buf = ByteArray(64 * 1024)
        val acc = ByteArrayOutputStream(body.size * 4)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n <= 0) break
            acc.write(buf, 0, n)
        }
        inf.end()
        acc.toByteArray()
    }.getOrNull()

    /** 一个 JSON 包 → 一条弹幕；不是 DANMU_MSG 就 null（礼物/上舰/在线人数都跳过） */
    private fun danmakuOf(txt: ByteArray): LiveDanmaku? {
        val obj = runCatching {
            AppJson.parseToJsonElement(txt.toString(Charsets.UTF_8)).jsonObject
        }.getOrNull() ?: return null
        val cmd = obj["cmd"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (!cmd.startsWith("DANMU_MSG")) return null
        val info = obj["info"]?.jsonArray ?: return null
        val text = (info.getOrNull(1) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        if (text.isNullOrBlank()) return null
        val userArr = info.getOrNull(2) as? JsonArray
        val user = (userArr?.getOrNull(1) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
        val metaArr = info.getOrNull(0) as? JsonArray
        val at = (metaArr?.getOrNull(4) as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull ?: 0L
        return LiveDanmaku(text = text, user = user, at = at)
    }

    /** 只在自检/排查时用：把某个房间的通道信息打一行日志 */
    suspend fun probe(roomId: String): String {
        val ep = endpoint(roomId)
        return if (ep == null) "上不了（getDanmuInfo 没给 token）"
        else "通（${ep.host}）"
    }
}

/** 供中间层与日志用的一行摘要，避免各处在拼字符串 */
internal fun JsonObject.str(name: String): String? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
