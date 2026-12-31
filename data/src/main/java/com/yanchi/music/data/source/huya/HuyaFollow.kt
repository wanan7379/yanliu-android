package com.yanchi.music.data.source.huya

import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveRoom
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 虎牙「订阅」（＝关注主播）的接口。
 *
 * ## 探到的端点（2026-12-31 宿主机实测，匿名可打）
 * - 查订阅状态：`GET api.huya.com/subscribe/getSubscribeStatus?from_key=<我的uid>&from_type=1&to_key=<主播uid>&to_type=2`
 *   → `{ "result":0, "status": 0, "subscribe_count": 8610115 }`（`status` = 1 已订阅、0 未订阅）。
 *   **匿名也回 200**，是这几个里唯一能验证形状的；`to_key` 要的是**主播 uid**，不是房间号。
 * - 订阅 / 取消订阅：`GET api.huya.com/subscribe/subscribe` / `.../unsubscribe`，参数同上，
 *   未登录回 `{"result":904}`。端点确实存在（同目录下其它名字一律回
 *   `not supported function`），**但 904 之后的分支与成功回包没有样本** —— 手上没有虎牙登录态。
 * - 订阅列表：`GET fw.huya.com/dispatch?do=subscribeList&page=1&pageSize=20`，未登录回
 *   `{"status":1401,"message":"未登录！"}`。`dispatch` 的服务名是白名单：`do=unsubscribe` /
 *   `getSubscribeList` / `addSubscribe` 一律回 `{"status":1004,"message":"serviceName=>xxx"}`，
 *   只有 `subscribe`（回 `9999 Subsrcibe error`）与 `subscribeList` 是注册过的。
 *   **这个列表的回包形状没样本**（要登录才给数据），所以 [parseList] 只能按字段别名兜：
 *   认不出房间号就回空，并把原文前 200 字打进日志，方便拿真登录态的人补一次字段。
 *
 * ## 为什么查/改都走 OkHttp
 * 这两条是纯 GET + JSONP，站点不校验签名，带上登录 cookie 就能用，起 WebView 太重。
 * （对比 [com.yanchi.music.data.source.douyu.DouyuFollow]：斗鱼的「改」必须现种 `acf_ccn`，只能走页面。）
 *
 * 全部失败路径都回空 / false，不抛：没登录、被限流、字段改名都当「这一轮没问到」，
 * 本地关注表仍由上层兜着显示。
 */
internal object HuyaFollow {

    private const val HOST = "www.huya.com"

    /** 订阅接口的根，`subscribe` / `unsubscribe` / `getSubscribeStatus` 挂在它下面 */
    private const val API = "https://api.huya.com/subscribe"

    /** 订阅列表（要登录态），见类注释 */
    private const val LIST = "https://fw.huya.com/dispatch"

    private const val UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun headers(ck: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.huya.com/",
        "Cookie" to ck,
        "Accept" to "application/json, text/plain, */*",
    )

    /**
     * 我的 uid。虎牙存在 cookie `yyuid` 里，个别账号只有 `udb_uid`。
     * 空 = 没登录（订阅是「我 → 主播」的关系，缺这一头就打不成）。
     */
    fun myUid(): String {
        val ck = HiddenShell.cookieOf(HOST)
        if (ck.isBlank()) return ""
        for (name in listOf("yyuid", "udb_uid")) {
            val v = Regex("(?:^|;\\s*)$name=(\\d+)").find(ck)?.groupValues?.get(1)
            if (!v.isNullOrBlank() && v != "0") return v
        }
        return ""
    }

    /**
     * 订阅 / 取消订阅一个主播。`hostUid` 是主播 **uid**（房间号要先经
     * [HuyaLiveSource.presenterUid] 换一次 —— 拿房间号打过去是「该主播不存在」）。
     *
     * 成功判据只有 `result == 0`；`904` 是未登录/风控，界面上不吞，日志里写清。
     */
    suspend fun setSubscribe(hostUid: String, on: Boolean): Boolean {
        if (hostUid.isBlank()) return false
        val me = myUid()
        if (me.isBlank()) {
            YLog.w("huya", "订阅：本地没有虎牙登录态（cookie 里没 yyuid），跳过 on=$on uid=$hostUid")
            return false
        }
        val act = if (on) "subscribe" else "unsubscribe"
        val url = "$API/$act?from_key=$me&from_type=1&to_key=$hostUid&to_type=2"
        val body = runCatching { Http.call(url, headers(HiddenShell.cookieOf(HOST))) { it.body.string() } }
            .getOrElse { e ->
                YLog.w("huya", "订阅请求失败 on=$on uid=$hostUid ${e.javaClass.simpleName} ${e.message}")
                return false
            }
        val r = parseResult(body)
        YLog.i("huya", "订阅 on=$on uid=$hostUid -> result=$r")
        return r == 0
    }

    /** 订阅列表（一页）。没登录 / 形状认不出都回空，见 [parseList] */
    suspend fun list(page: Int = 1, size: Int = 20): List<LiveRoom> {
        val ck = HiddenShell.cookieOf(HOST)
        if (ck.isBlank()) {
            YLog.w("huya", "订阅列表：本地没有虎牙登录态，跳过")
            return emptyList()
        }
        val url = "$LIST?do=subscribeList&page=$page&pageSize=$size"
        val body = runCatching { Http.call(url, headers(ck)) { it.body.string() } }.getOrElse { e ->
            YLog.w("huya", "订阅列表失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        return parseList(body)
    }

    // ---------------- 解析 ----------------

    /** `{"result":0,...}` → 0；不是 JSON 或没有 result 回 -1 */
    internal fun parseResult(body: String): Int = runCatching {
        AppJson.parseToJsonElement(body).jsonObject["result"]?.jsonPrimitive?.intOrNull ?: -1
    }.getOrElse { -1 }

    /**
     * `{"status":200,"data":{...}}` → 订阅的直播间。
     *
     * 回包形状**没有真机样本**（未登录只给 1401），所以：
     * 1. 先认包一层 `data`：可能是数组，也可能是 `list` / `datas` / `rooms` 这几种键名之一；
     * 2. 每条按字段别名取房间号（`lProfileRoom` / `profileRoom` …）—— **必须有房间号**，
     *    只有 uid 的条目不收（虎牙拿 uid 进房会回「该主播不存在」，收下只会是一张点开报错的卡）；
     * 3. 一条都没收下就把原文前 200 字打进日志：拿到真登录态的人贴一条日志就能补准字段。
     */
    internal fun parseList(body: String): List<LiveRoom> {
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrElse {
            YLog.w("huya", "订阅列表不是 JSON：${body.take(120)}")
            return emptyList()
        }
        val code = root["status"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 200) {
            YLog.w(
                "huya",
                "订阅列表 status=$code ${root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()}",
            )
            return emptyList()
        }
        val items = pickArray(root["data"]) ?: run {
            YLog.w("huya", "订阅列表形状没认出来，原文：${body.take(200)}")
            return emptyList()
        }
        val rooms = items.mapNotNull { el -> (el as? JsonObject)?.let { roomOf(it) } }
        if (rooms.isEmpty()) {
            YLog.w("huya", "订阅列表 ${items.size} 条都没房间号，原文：${body.take(200)}")
        } else {
            YLog.i("huya", "订阅列表 -> ${rooms.size} 间（共 ${items.size} 条）")
        }
        return rooms
    }

    private fun pickArray(data: JsonElement?): List<JsonElement>? {
        (data as? JsonArray)?.let { return it }
        val o = data as? JsonObject ?: return null
        for (k in listOf("list", "datas", "rooms", "roomList", "subscribeList", "data")) {
            (o[k] as? JsonArray)?.let { return it }
        }
        return null
    }

    private fun roomOf(o: JsonObject): LiveRoom? {
        val rid = firstStr(o, "lProfileRoom", "profileRoom", "lRoomId", "roomId")
            ?.takeIf { it.isNotBlank() && it != "0" } ?: return null
        val anchor = firstStr(o, "sNick", "nick", "sAnchorName", "nickname").orEmpty()
        val area = firstStr(o, "sGameFullName", "gameFullName").orEmpty()
        val title = firstStr(o, "sRoomName", "roomName", "sIntroduction", "introduction").orEmpty()
            .ifBlank { area }
        if (title.isBlank() && anchor.isBlank()) return null
        return LiveRoom(
            id = rid,
            uid = firstStr(o, "lUid", "uid", "lPresenterUid")?.toLongOrNull() ?: 0L,
            title = title,
            anchor = anchor,
            avatar = firstStr(o, "sAvatar180", "avatar180", "sAvatar").orEmpty(),
            cover = firstStr(o, "sScreenshot", "screenshot").orEmpty(),
            online = firstStr(o, "lTotalCount", "totalCount")?.toLongOrNull() ?: 0L,
            area = area,
            sourceId = "huya",
            // 订阅列表里在播的人家自己会标，但字段名没样本，状态照实留空（源没给）
            liveStatus = "",
        )
    }

    private fun firstStr(o: JsonObject, vararg keys: String): String? {
        for (k in keys) {
            val v = o[k]?.jsonPrimitive?.contentOrNull
            if (!v.isNullOrBlank()) return v
        }
        return null
    }
}
