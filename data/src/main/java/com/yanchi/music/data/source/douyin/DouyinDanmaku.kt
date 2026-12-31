package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveDanmaku
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * 抖音直播弹幕。
 *
 * 链路：房间页算出 `signature`（见 [DouyinWsSign]）→ 连 `webcast/im/push/v2/` →
 * 收 `PushFrame`（gzip 过的 `Response`）→ 回 ack → 心跳保活。
 *
 * 三条容易踩的：
 * 1. `room_id` 是**内部 id**（`data.data[0].id_str`），不是地址栏那个 `web_rid`；
 * 2. 收到 `needAck` 必须回 ack，不回服务端三秒左右断连，看起来和网络差一模一样；
 * 3. `heartbeatDuration` 为 0 时按 10s 自己发 `payloadType=hb`。
 *
 * 尚未真机实测：`signature` 的产出依赖页面 `frontierSign`（无登录态时可能不初始化），
 * 真跑失败会停在「这个房间没有弹幕」，不弹错误 —— 弹幕是锦上添花，不能拖累播放。
 */
internal object DouyinDanmaku {

    private const val HOST = "wss://webcast5-ws-web-lf.douyin.com/webcast/im/push/v2/"

    /** 与 [DouyinLiveSource] 抓包用的那条 UA 保持一致 */
    private const val UA = "Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 断线重连的退避上限 */
    private const val MAX_BACKOFF = 30_000L

    /** 找不到心跳时长时的兜底间隔 */
    private const val BEAT_MS = 10_000L

    /**
     * 一个房间的弹幕流。`webRid` 只用来当 Referer / 开签名页，`internalId` 才是 ws 认的房号。
     * 签名拿不到就安静结束，不重试到天荒地老（重试也拿不到，只会白开页面）。
     */
    fun flow(webRid: String, internalId: String): Flow<LiveDanmaku> = flow {
        if (internalId.isBlank()) {
            YLog.w("douyin", "抖音弹幕 room=$webRid 没有内部 id，跳过")
            return@flow
        }
        var backoff = 2_000L
        while (currentCoroutineContext().isActive) {
            val unsigned = wsUrl(internalId)
            val sig = DouyinWsSign.sign("https://live.douyin.com/$webRid", unsigned)
            if (sig.isBlank()) {
                YLog.w("douyin", "抖音弹幕 room=$webRid 没拿到 signature，这次不开弹幕")
                return@flow
            }
            val n = connect("$unsigned&signature=$sig", webRid)
            if (n > 0) backoff = 2_000L
            YLog.i("douyin", "抖音弹幕 room=$webRid 断开，${backoff}ms 后重连（本轮 $n 条）")
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
        }
    }

    /** ws 地址（不含 signature）。参数和页面播放器一致，缺参数会被网关直接 4xx */
    internal fun wsUrl(internalId: String): String = HOST + "?app_name=douyin_web" +
        "&version_code=180800&webcast_sdk_version=1.0.14-beta.0" +
        "&update_version_code=1.0.14-beta.0&compress=gzip&device_platform=web" +
        "&cookie_enabled=true&screen_width=1440&screen_height=900" +
        "&browser_language=zh-CN&browser_platform=Linux%20x86_64" +
        "&browser_name=Chrome&browser_version=134.0.0.0" +
        "&os_name=Linux&os_version=aarch64&tz_name=Asia%2FShanghai" +
        "&aid=6383&live_id=1&did_rule=3&endpoint=live_pc&support_wrds=1" +
        "&user_unique_id=${DouyinWsSign.userUniqueId()}&im_path=/webcast/im/fetch/" +
        "&identity=audience&need_persist_msg_count=15&insert_task_id=&live_reason=" +
        "&room_id=$internalId&heartbeatDuration=0"

    /** 连一次，收到关闭为止；返回本轮推出去的条数（给退避用） */
    private suspend fun connect(url: String, roomId: String): Int {
        var n = 0
        socket(url, roomId).collect { n++ }
        return n
    }

    private fun socket(url: String, roomId: String): Flow<LiveDanmaku> = callbackFlow {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Origin", "https://live.douyin.com")
            .header("Referer", "https://live.douyin.com/$roomId")
            .build()

        var logId = 0L
        var beatMs = BEAT_MS
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                YLog.i("douyin", "抖音弹幕 room=$roomId ws 已连上")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val resp = runCatching { DouyinProto.response(DouyinProto.frame(bytes.toByteArray()) ?: return) }
                    .getOrElse { e ->
                        YLog.w("douyin", "抖音弹幕解帧失败 ${e.javaClass.simpleName} ${e.message}")
                        return
                    } ?: return
                if (logId == 0L) logId = 1L
                if (resp.heartbeatMs > 0L) beatMs = resp.heartbeatMs
                if (resp.needAck) {
                    webSocket.send(ByteString.of(*DouyinProto.ack(logId, resp.internalExt)))
                }
                for (m in resp.messages) {
                    if (m.method != "WebcastChatMessage") continue
                    val chat = runCatching { DouyinProto.chat(m.payload) }.getOrNull() ?: continue
                    trySend(LiveDanmaku(text = chat.text, user = chat.user))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                YLog.w(
                    "douyin",
                    "抖音弹幕 room=$roomId 断开：${t.javaClass.simpleName} ${t.message ?: ""}" +
                        if (response != null) "（HTTP ${response.code}）" else "",
                )
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                YLog.i("douyin", "抖音弹幕 room=$roomId 服务端关闭 code=$code reason=$reason")
                close()
            }
        }
        val ws = Http.client.newWebSocket(req, listener)

        // 心跳：服务端给 heartbeatDuration 就按它的，没给按 10s
        val beat = launch {
            while (isActive) {
                delay(beatMs)
                ws.send(ByteString.of(*DouyinProto.heartbeat(logId)))
            }
        }

        awaitClose {
            beat.cancel()
            runCatching { ws.close(1000, "bye") }
        }
    }
}
