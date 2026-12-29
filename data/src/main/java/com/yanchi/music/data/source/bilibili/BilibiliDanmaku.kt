package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.source.DanmakuSendResult
import com.yanchi.music.data.source.LiveEmoticon
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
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
import okhttp3.FormBody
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
 * - 不处理礼物/上舰那类 `SEND_GIFT`：本轮只做弹幕，别的消息留着以后按需加。
 *
 * 0.24.21 补上 [history]：`gethistory` 历史弹幕当时「没登录态没法验证字段」而跳过，
 * 2026-12-29 用真实登录态验过（带 SESSDATA 回 200 + `data.room`/`data.admin` 各 10 条，
 * 去掉 SESSDATA 回两个空数组），字段与顺序见 [parseHistory]。
 */
internal object BilibiliDanmaku {

    /**
     * 弹幕文本上限 100 字（码位）：B 站网页输入框就是 `0/100`，普通账号也按这个发得出去。
     * 原先写 20 是我按「文档经验值」猜的，实际把用户能打的字砍掉了五分之四。
     */
    const val MAX_LEN = 100

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 心跳间隔：B 站 30 秒不心跳就断，这里比它短一点 */
    private const val HEARTBEAT_MS = 25_000L

    /** 历史弹幕缓存：60 秒内重复开流不再重拉，免得界面每 3 秒被同一批老弹幕刷一遍 */
    private val historyCache =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<LiveDanmaku>>>()
    private const val HISTORY_TTL_MS = 60_000L

    /** 开流序号：日志里能分清「WS 重连」和「整条流被重新收集」 */
    private val flowSeq = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()

    /** 一个房间的接入口。两个字段都是服务端当次下发的，不能缓存 */
    private class Endpoint(val host: String, val token: String)

    /**
     * 进房弹幕流 = **历史一次性 + 实时 WebSocket**。
     *
     * 为什么历史放外面而不是塞进 `callbackFlow` 里：WS 掉线会 `retryWhen` 重连，
     * 塞在里面就会每重连一次把历史重发一遍（同一批老弹幕反复刷屏）。放在外面只发一次。
     */
    fun flow(roomId: String): Flow<LiveDanmaku> = flow {
        val n = flowSeq.getOrPut(roomId) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
        YLog.i("danmaku", "B站弹幕 room=$roomId 第 $n 次开流")
        emitAll(historyFlow(roomId))
        emitAll(wsFlow(roomId))
    }

    private fun historyFlow(roomId: String): Flow<LiveDanmaku> = flow {
        history(roomId).forEach { emit(it) }
    }

    fun wsFlow(roomId: String): Flow<LiveDanmaku> = callbackFlow {
        val ep = endpoint(roomId)
        if (ep == null) {
            YLog.w("danmaku", "B站弹幕 room=$roomId：没拿到通道地址（getDanmuInfo 失败），这个房间先没有弹幕")
            close()
            return@callbackFlow
        }
        // 身份：有 DedeUserID 就按登录身份走（uid 与 Cookie 一致），没有就纯游客
        val uid = AuthHeaders.value("https://www.bilibili.com", "DedeUserID")?.toLongOrNull() ?: 0L
        val buvid = AuthHeaders.value("https://www.bilibili.com", "buvid3").orEmpty()
        val buvidJson = if (buvid.isBlank()) "" else ""","buvid":"$buvid""""
        // 游客态只给 buvid，**绝不能不匹配地把 SESSDATA 一起带上**：那就是上面那个「认证完被掐」。
        // 登录态给整条 Cookie（含 SESSDATA），uid 也取自同一条 Cookie，身份自洽。
        val cookie = if (uid > 0L) {
            AuthHeaders.cookie("https://www.bilibili.com")
        } else {
            AuthHeaders.cookie("https://www.bilibili.com")
                .split(";")
                .map { it.trim() }
                .filter { it.startsWith("buvid") }
                .joinToString("; ")
        }
        val req = Request.Builder()
            .url("wss://${ep.host}/sub")
            .header("User-Agent", UA)
            .header("Origin", "https://live.bilibili.com")
            .header("Referer", "https://live.bilibili.com/$roomId")
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
            .build()

        var opened = false
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                // op=7 认证。**uid 必须和握手 Cookie 里的身份一致**：
                // 之前固定写 uid=0，而握手又被 Http 那层自动注入了带 SESSDATA 的整条登录 Cookie，
                // 服务端看到「游客 uid + 已登录 Cookie」这种自相矛盾的身份，认证完立刻掐线。
                // 2026-12-29 11:59 的真机日志就是这个形状：连上 -> 已发认证 -> 1 秒内 EOFException。
                val auth = """{"uid":$uid,"roomid":$roomId,"protover":2,"platform":"web","type":2,"key":"${ep.token}"$buvidJson}"""
                webSocket.send(ByteString.of(*packet(7, auth.toByteArray())))
                YLog.i("danmaku", "B站弹幕 room=$roomId 连上 ${ep.host}，已发认证（uid=$uid buvid=${if (buvid.isBlank()) "无" else "有"}）")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val frame = bytes.toByteArray()
                ackOf(frame)?.let { ack ->
                    // op=8 是认证结果。**必须打出来**：code!=0 就是被拒的原因，
                    // 之前这一段被静默丢掉，只剩一句「断开：EOFException」，查不出是谁掐的。
                    if (ack.contains("\"code\":0") || ack.contains("\"code\": 0")) {
                        YLog.i("danmaku", "B站弹幕 room=$roomId 认证通过 $ack")
                    } else {
                        YLog.w("danmaku", "B站弹幕 room=$roomId 认证被拒 $ack")
                    }
                }
                runCatching { parse(frame) }
                    .onSuccess { list -> list.forEach { trySend(it) } }
                    .onFailure { YLog.w("danmaku", "B站弹幕解包失败 ${it.javaClass.simpleName} ${it.message}") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                YLog.w(
                    "danmaku",
                    "B站弹幕 room=$roomId 断开：${t.javaClass.simpleName} ${t.message ?: ""}" +
                        if (response != null) "（HTTP ${response.code}）" else "",
                )
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                YLog.w("danmaku", "B站弹幕 room=$roomId 服务端关闭 code=$code reason=$reason")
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
            delay(1_500L * (attempt + 1))
            true
        } else {
            YLog.w("danmaku", "B站弹幕重连放弃（连续 3 次失败）——这个房间先没有实时弹幕，历史仍在")
            false
        }
    }

    // ---------- 历史弹幕（进房首屏那几条） ----------

    internal fun historyUrl(roomId: String): String =
        "https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=$roomId&room_type=0"

    /**
     * 历史弹幕。**2026-12-29 用真实登录态在宿主验过**：
     * - 带 `SESSDATA`：200、`code=0`、`data.room` 与 `data.admin` 各 10 条；
     * - 去掉 `SESSDATA`：同样 200，但两个数组都是空 —— 所以**没登录直接不发请求**。
     *
     * 失败只记日志回空列表：历史拿不到不能影响后面的实时 WS，弹幕是锦上添花。
     */
    internal suspend fun history(roomId: String): List<LiveDanmaku> {
        if (roomId.isBlank()) return emptyList()
        val hit = historyCache[roomId]
        if (hit != null && System.currentTimeMillis() - hit.first < HISTORY_TTL_MS) {
            YLog.i("danmaku", "B站历史弹幕 room=$roomId -> 复用缓存 ${hit.second.size} 条")
            return hit.second
        }
        if (!AuthHeaders.contains("https://www.bilibili.com", "SESSDATA")) {
            YLog.i("danmaku", "B站历史弹幕 room=$roomId：没登录，跳过（未登录只会回空数组）")
            return emptyList()
        }
        val headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://live.bilibili.com/$roomId",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to AuthHeaders.cookie("https://www.bilibili.com"),
        )
        val body = runCatching {
            Http.call(historyUrl(roomId), headers, raw = true) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w("danmaku", "B站历史弹幕 room=$roomId 请求失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: run {
            YLog.w("danmaku", "B站历史弹幕 room=$roomId 回包不是 JSON（${body.length} 字节）")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull
        if (code != 0) {
            YLog.w(
                "danmaku",
                "B站历史弹幕 room=$roomId code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}",
            )
            return emptyList()
        }
        return parseHistory(root).also {
            historyCache[roomId] = System.currentTimeMillis() to it
            YLog.i("danmaku", "B站历史弹幕 room=$roomId -> ${it.size} 条")
        }
    }

    /**
     * `gethistory` 回包 → 弹幕列表。`data.room`（普通）与 `data.admin`（房管）同构：
     * `text` / `nickname` / `timeline`（北京时间 `yyyy-MM-dd HH:mm:ss`，用 [biliLiveTime] 解）。
     *
     * 两边各自按 timeline 升序，合并后仍按 `at` 升序；`at=0` 的排最后 ——
     * 站点哪天把格式改了，别让那几条插到首屏中间去。
     */
    internal fun parseHistory(root: JsonObject): List<LiveDanmaku> {
        val data = root["data"] as? JsonObject ?: return emptyList()
        val out = ArrayList<LiveDanmaku>(20)
        for (key in listOf("room", "admin")) {
            for (el in (data[key] as? JsonArray).orEmpty()) {
                val o = el as? JsonObject ?: continue
                val text = o.str("text").orEmpty()
                if (text.isBlank()) continue
                out += LiveDanmaku(
                    text = text.trim(),
                    user = o.str("nickname").orEmpty(),
                    at = biliLiveTime(o.str("timeline")),
                )
            }
        }
        return out.sortedWith(compareBy { if (it.at <= 0L) Long.MAX_VALUE else it.at })
    }

    // ---------- 平台表情 ----------

    /**
     * 拉这个房间能发的平台表情。
     *
     * 实测（2026-12-29，宿主机带真实登录态）：`GetEmoticons?platform=pc&room_id=X` 回 `code=0`，
     * `data.data[]` 四个包：`emoji`(type 3, 82 个，码形如 `[dog]`／`[大笑]`)、`通用表情`(type 1)、
     * `房间专属表情`(type 2)、`装扮表情`(type 5)。每个表情带 `emoji` 码、`url`、`emoticon_unique`。
     *
     * **只取 type 3**：其余三类的「码」是纯文本（`啊`／`你已急哭`／`酷仔`），要真发得靠
     * `emoticon_unique` 定向发送，宿主机没验过也就没做；而 type 3 的码是方括号占位，
     * 正好就是别人的弹幕里出现的 `[大笑]`，渲染和发送都能闭环。
     *
     * `platform=web` 回 `500` 空表，必须 `pc`。
     */
    internal suspend fun emoticons(roomId: String): List<LiveEmoticon> {
        if (roomId.isBlank()) return emptyList()
        val hit = emoteCache[roomId]
        if (hit != null && System.currentTimeMillis() - hit.first < EMOTE_TTL_MS) return hit.second
        val headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://live.bilibili.com/$roomId",
            "Origin" to "https://live.bilibili.com",
            "Cookie" to AuthHeaders.cookie("https://www.bilibili.com"),
        )
        val raw = runCatching {
            Http.call(
                "https://api.live.bilibili.com/xlive/web-ucenter/v2/emoticon/GetEmoticons" +
                    "?platform=pc&room_id=$roomId",
                headers,
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w("danmaku", "B站表情 room=$roomId 请求失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrNull()
        if (root == null) {
            YLog.w("danmaku", "B站表情 room=$roomId 回包不是 JSON（${raw.length} 字节）")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull
        if (code != 0) {
            YLog.w("danmaku", "B站表情 room=$roomId code=$code ${root.str("message").orEmpty()}")
            return emptyList()
        }
        val out = parseEmoticons(root)
        emoteCache[roomId] = System.currentTimeMillis() to out
        YLog.i("danmaku", "B站表情 room=$roomId -> ${out.size} 个")
        return out
    }

    /**
     * `GetEmoticons` 回包 → 表情表。**纯函数**，用真样本钉住：
     * 只收 `pkg_type==3`（方括号码）、只收 `http→https` 后仍是 https 的、`unique` 必须非空。
     * 其余三类（通用/房间/装扮）的「码」是纯文本，宿主机没验过定向发送，一律不进表。
     */
    internal fun parseEmoticons(root: JsonObject): List<LiveEmoticon> {
        val out = ArrayList<LiveEmoticon>(96)
        for (pkg in ((root["data"] as? JsonObject)?.get("data") as? JsonArray).orEmpty()) {
            val o = pkg as? JsonObject ?: continue
            if (o["pkg_type"]?.jsonPrimitive?.intOrNull != 3) continue
            for (el in (o["emoticons"] as? JsonArray).orEmpty()) {
                val e = el as? JsonObject ?: continue
                val emoji = e.str("emoji").orEmpty().trim()
                val unique = e.str("emoticon_unique").orEmpty().trim()
                val url = e.str("url").orEmpty().trim().replaceFirst("http://", "https://")
                if (emoji.startsWith("[") && emoji.endsWith("]") &&
                    url.startsWith("https://") && unique.isNotBlank()
                ) {
                    out += LiveEmoticon(code = emoji, url = url, unique = unique)
                }
            }
        }
        return out
    }

    /** 表情码 → 服务端唯一键。发送表情要用它，列表只认码 */
    private val emoteCache =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<LiveEmoticon>>>()
    private const val EMOTE_TTL_MS = 10 * 60_000L

    // ---------- 发送弹幕 ----------

    /**
     * 发一条直播弹幕。
     *
     * **接口存在性验过**（未登录 200 + `{"code":-101,"message":"账号未登录"}`），
     * **真发没做过**：那要念澄的账号真机授权，宿主机上不拿别人账号试（有频控/封禁风险）。
     * 参数按 bilibili-API-collect 的 web 表单来，`csrf` 取登录 Cookie 里的 `bili_jct`。
     */
    internal suspend fun send(roomId: String, text: String): DanmakuSendResult {
        val msg = text.trim()
        if (msg.isEmpty()) return DanmakuSendResult.Failed("说点什么再发")
        if (msg.codePointCount(0, msg.length) > MAX_LEN) {
            return DanmakuSendResult.Failed("B 站弹幕最多 $MAX_LEN 个字")
        }
        if (!AuthHeaders.contains("https://www.bilibili.com", "SESSDATA")) {
            return DanmakuSendResult.Failed("登录后才能发弹幕")
        }
        val csrf = AuthHeaders.value("https://www.bilibili.com", "bili_jct")
        if (csrf.isNullOrBlank()) return DanmakuSendResult.Failed("登录态里缺 bili_jct，请重新登录一次")

        // 整条只发一个表情（`[dog]` 这种）就走图片表情：`dm_type=1` + `emoticon_unique`。
        // 混着文字的照旧按纯文本发 —— B 站一条弹幕只能带一个表情图，掺字会被服务端拒。
        val emote = emoticons(roomId).firstOrNull { it.code == msg }
        val form = FormBody.Builder()
            .add("roomid", roomId)
            .add("msg", msg)
            .add("csrf", csrf)
            .add("csrf_token", csrf)
            .add("rnd", (System.currentTimeMillis() / 1000).toString())
            .add("fontsize", "25")
            .add("color", "16777215")
            .add("mode", "1")
            .add("bubble", "0")
            .add("room_type", "0")
            .apply {
                if (emote != null) {
                    add("dm_type", "1")
                    add("emoticon_unique", emote.unique)
                }
            }
            .build()
        val headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://live.bilibili.com/$roomId",
            "Origin" to "https://live.bilibili.com",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to AuthHeaders.cookie("https://www.bilibili.com"),
        )
        val raw = runCatching {
            Http.call("https://api.live.bilibili.com/msg/send", headers, body = form, raw = true) {
                it.body?.string().orEmpty()
            }
        }.getOrElse { e ->
            YLog.w("danmaku", "B站发弹幕 room=$roomId 请求失败 ${e.javaClass.simpleName} ${e.message}")
            return DanmakuSendResult.Failed("网络不通，稍后再试")
        }
        val obj = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrNull()
        if (obj == null) {
            YLog.w("danmaku", "B站发弹幕 room=$roomId 回包不是 JSON（${raw.length} 字节）")
            return DanmakuSendResult.Failed("服务端回包看不懂")
        }
        val code = obj["code"]?.jsonPrimitive?.intOrNull
        val result = mapSendCode(code, obj["message"]?.jsonPrimitive?.contentOrNull)
        YLog.i(
            "danmaku",
            "B站发弹幕 room=$roomId code=$code -> $result" +
                if (emote != null) "（图片表情 ${emote.unique}）" else "（纯文本）",
        )
        return result
    }

    /** `msg/send` 的 code → 界面结果。纯函数：真发要账号授权，这里先让单测把映射钉住 */
    internal fun mapSendCode(code: Int?, serverMessage: String?): DanmakuSendResult = when (code) {
        0 -> DanmakuSendResult.Ok
        -101 -> DanmakuSendResult.Failed("账号未登录，去「我的 → 登录」再回来")
        -111 -> DanmakuSendResult.Failed("CSRF 校验失败，重新登录一次")
        -400 -> DanmakuSendResult.Failed("参数被拒（房间或文本不合法）")
        1003212 -> DanmakuSendResult.Failed("弹幕太长了")
        10031 -> DanmakuSendResult.Failed("发得太快，歇一下再发")
        else -> DanmakuSendResult.Failed(serverMessage?.takeIf { it.isNotBlank() } ?: "发送失败（code=$code）")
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

    /** 取认证结果（op=8）：只有这一种包需要看正文，其余（心跳回包 op=3）不看 */
    private fun ackOf(frame: ByteArray): String? {
        var p = 0
        while (p + 16 <= frame.size) {
            val len = getInt(frame, p)
            if (len < 16 || p + len > frame.size) return null
            val op = getInt(frame, p + 8)
            if (op == 8) return frame.copyOfRange(p + 16, p + len).toString(Charsets.UTF_8).take(160)
            p += len
        }
        return null
    }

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
