package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSecond
import com.yanchi.music.data.source.DanmakuSendResult
import com.yanchi.music.data.source.LiveEmoticon
import com.yanchi.music.data.source.LivePlay
import com.yanchi.music.data.source.LiveQuality
import com.yanchi.music.data.source.LiveSort
import com.yanchi.music.data.source.LiveSource
import com.yanchi.music.data.source.LiveState
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * B 站直播。只做两件事：推荐流一页、按词搜一页。
 *
 * **两个接口都是 2026-12-27 用真请求逐条验过的**（不是抄文档）：
 *
 * 1. 推荐流 `room/v1/room/get_user_recommend?page=&page_size=`
 *    —— 必须带 `buvid3` + `buvid4` 的 Cookie，不带直接 `-352`（风控校验失败）；
 *    带了就 `code=0` + 30 条，字段有 `roomid/uid/uname/face/user_cover/system_cover/online/areaName/watched_show`。
 *    第一版试的 `x/web-interface/wbi/index/top/feed/rcmd` 是 **404**（那条路径已经不在了）。
 *
 * 2. 搜索 `x/web-interface/search/type?search_type=live&keyword=&page=`
 *    —— `data.result` 是个**对象**（不是数组），里面 `live_room` 才是列表；
 *    直接按数组读会炸（`KeyError: slice`）。`cate_name` 带 `<em class="keyword">` 高亮标签，要剥。
 *
 * 不继承 `HttpSource`：那个基类是给音乐源用的（它本身就是 `MusicSource`），
 * 直播源往里塞会变成「能往热歌池交歌」。这里直接走 `Http.call`。
 */
class BilibiliLiveSource : LiveSource {

    override val id = "bilibili"
    override val liveName = "B站直播"
    override val nativePlay = true

    /** 分区排序：人气（`online`）/ 最新开播（`live_time`）都在 `getRoomList` 真打验过 */
    override val areaSorts: List<String> = listOf(LiveSort.HOT, LiveSort.LATEST)

    /** 兜底网页：`live.bilibili.com/{房间号}`。地址形态是站点自己的事，不给界面去拼 */
    override fun webUrl(roomId: String): String = "https://live.bilibili.com/$roomId"

    /**
     * 直播弹幕。**B 站是第一个接上的源**（念澄 2026-12-28：「解决好之后看看各个源怎么接入弹幕」）。
     * 协议细节与实测记录见 [BilibiliDanmaku]。别的源没有这个能力，接口默认 null，界面就不画弹幕层。
     */
    override fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? =
        if (roomId.isBlank()) null else BilibiliDanmaku.flow(roomId)

    /**
     * 发弹幕：B 站这个站**能做到**（`msg/send` 存在，未登录回 `-101`），所以这里开成 true，
     * 界面才画输入条。能不能真发出去由登录态决定，看 [sendDanmaku] 的返回。
     */
    override val danmakuSendable: Boolean get() = true

    override val danmakuMaxLen: Int get() = BilibiliDanmaku.MAX_LEN

    override suspend fun emoticons(roomId: String): List<LiveEmoticon> =
        if (roomId.isBlank()) emptyList() else BilibiliDanmaku.emoticons(roomId)

    override suspend fun sendDanmaku(roomId: String, text: String): DanmakuSendResult =
        if (roomId.isBlank()) DanmakuSendResult.Failed("房间号为空") else BilibiliDanmaku.send(roomId, text)

    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 拿 buvid3/4 拼 Cookie：直播接口和空间接口一样，认这个不认自己编的 UUID */
    private suspend fun cookieOrNull(): String? {
        val fp = runCatching { Buvid.finger(mapOf("User-Agent" to ua, "Referer" to "https://www.bilibili.com/")) }
            .getOrNull() ?: return null
        return "buvid3=${fp.first}; buvid4=${fp.second}; b_nut=${System.currentTimeMillis() / 1000}"
    }

    private suspend fun getJson(url: String, referer: String): JsonObject {
        val ck = cookieOrNull()
        val headers = buildMap {
            put("User-Agent", ua)
            put("Referer", referer)
            put("Origin", "https://live.bilibili.com")
            put("Accept", "application/json, text/plain, */*")
            if (ck != null) put("Cookie", ck)
        }
        val body = Http.call(url, headers) { it.body?.string().orEmpty() }
        return com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
    }

    /**
     * 推荐流只取前三页（page 0..2）。
     *
     * `get_user_recommend?page=n` **不是稳定分页，是「换一批」**：同一个 page 换一天再问，
     * 回来的是另一批。要继续翻，第 4 页之后返回的仍是这个池子里抽出来的东西，
     * 和前面高度重叠。以前一路问下去，`LiveHub` 按 `sourceId:id` 去重之后越翻越少，
     * 界面就成了「翻两三页没新内容还在转圈」。
     *
     * 所以这里是**源自己说「到底了」**：返回空列表，`LiveHub.collect` 的 `exhausted`
     * 会把 B 站这一路标成到底，后面的页不再问它。虎牙/斗鱼是稳定分页，不受影响。
     */
    private val recommendPages = 3

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        val p = page.coerceAtLeast(0)
        if (p >= recommendPages) {
            YLog.i(id, "直播推荐 p=${p + 1} 超过 ${recommendPages} 页上限（换一批语义），记为到底")
            return emptyList()
        }
        val url = "https://api.live.bilibili.com/room/v1/room/get_user_recommend" +
            "?page=${p + 1}&page_size=${size.coerceIn(1, 30)}"
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播推荐失败 p=${p + 1} ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播推荐 code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        val arr: JsonArray = root["data"]?.let { if (it is JsonArray) it else null } ?: return emptyList()
        val list = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        YLog.i(id, "直播推荐 p=${p + 1} -> ${list.size} 条")
        return list
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val p = page.coerceAtLeast(0)
        val url = "https://api.bilibili.com/x/web-interface/search/type" +
            "?search_type=live&keyword=${enc(kw)}&page=${p + 1}"
        val root = runCatching { getJson(url, "https://search.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播搜索失败 kw=$kw ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播搜索 code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        // data.result 是对象：{live_room:[...], live_user:[...]}。按数组读会炸。
        val result = root["data"]?.jsonObject?.get("result")
        val rooms = when (result) {
            is JsonArray -> result
            is JsonObject -> result["live_room"] as? JsonArray
            else -> null
        } ?: return emptyList()
        val list = rooms.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            parseRoom(o, searchMode = true)
        }
        YLog.i(id, "直播搜索 kw=$kw p=${p + 1} -> ${list.size} 条")
        return list
    }

    /**
     * 分区树 + 按分区要房间。**2026-12-28 真打验过**：
     *
     * - 分区树 `room/v1/Area/getList?show_pinyin=1`：无签名、无 Cookie，`code=0`，
     *   返回 网游(118 子) / 手游(205) / 单机(91) / 娱乐(5) / 电台(3) / 虚拟主播(7) / 聊天室(3) / 生活(11)。
     * - 分区房间 `room/v3/area/getRoomList?platform=web&parent_area_id=&area_id=&sort_type=online&page=&page_size=`：
     *   **连 buvid 都不用**，裸 GET 就 `code=0` + 30 条（`data.count` 是总数）。
     *   之前走的 `xlive/web-interface/v1/second/getList` 回 -352，不是缺身份，是**接口本身要 wbi**，
     *   而这条 v3 老接口不要；替它是自找麻烦。
     * - 排序 `sort_type=live_time`（最新开播）2026-12-28 真打验过：一级 `parent=2,area=0` 与二级
     *   `parent=2,area=86` 都 `code=0` + 30 条，与 `online` 顺序完全不同；逐房问 `getRoomBaseInfo`，
     *   `live_time` 严格递减（`online` 那份不是）。所以只给 B 站声明 [areaSorts]，虎牙/斗鱼保持默认。
     */
    override val searchable = true
    override val hasAreas = true

    override suspend fun areas(): List<LiveArea> {
        val url = "https://api.live.bilibili.com/room/v1/Area/getList?show_pinyin=1"
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播分区树失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播分区树 code=$code")
            return emptyList()
        }
        val arr = root["data"] as? JsonArray ?: return emptyList()
        val out = ArrayList<LiveArea>()
        for (el in arr) {
            val p = el as? JsonObject ?: continue
            val pid = p["id"]?.jsonPrimitive?.intOrNull?.toString() ?: continue
            val pname = p["name"].str()
            if (pname.isBlank()) continue
            // 跨源归并组：和虎牙同类的并到一起，界面第一排 chip 才会只出现一次「网游」
            //   B 站「赛事」(13) 是电竞比赛，虎牙把同类放在「网游竞技」页下 → 并进「网游」
            //   其余各一级（虚拟主播/聊天室/生活/知识/电台/互动玩法/购物）虎牙没有同类，自己成组
            val group = when (pid) {
                "2", "13" -> "网游"
                "3" -> "手游"
                "6" -> "单机游戏"
                "1" -> "娱乐"
                else -> pname
            }
            out += LiveArea(id = pid, name = pname, sourceId = id, group = group)
            (p["list"] as? JsonArray)?.forEach { c ->
                val o = c as? JsonObject ?: return@forEach
                val cid = o["id"]?.jsonPrimitive?.intOrNull?.toString() ?: return@forEach
                val cname = (o["name"] ?: o["subName"]).str()
                if (cname.isNotBlank()) {
                    out += LiveArea(
                        id = cid, name = cname, parentId = pid, parentName = pname,
                        sourceId = id, group = group,
                    )
                }
            }
        }
        YLog.i(id, "直播分区树 ${out.count { it.isChild }} 个二级 / ${out.count { !it.isChild }} 个一级")
        return out
    }

    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        if (parentId.isBlank()) return emptyList()
        val p = page.coerceAtLeast(0)
        val sortType = areaSortType(sort)
        val url = areaRoomsUrl(parentId, areaId, p, size, sort)
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "分区房间失败 parent=$parentId area=$areaId ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "分区房间 code=$code parent=$parentId area=$areaId")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["list"] as? JsonArray ?: return emptyList()
        val list = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        YLog.i(id, "分区房间 parent=$parentId area=$areaId sort=$sortType p=${p + 1} -> ${list.size} 条")
        return list
    }

    /** [LiveSort] 键 → B 站 `sort_type`；不认识的键回落到默认人气 */
    internal fun areaSortType(sort: String): String = when (sort) {
        LiveSort.LATEST -> "live_time"
        else -> "online"
    }

    /** 单独抽出来给单测核对 `sort_type` / 页码 / 每页上限，不联网 */
    internal fun areaRoomsUrl(parentId: String, areaId: String, page: Int, size: Int, sort: String): String {
        val p = page.coerceAtLeast(0)
        return "https://api.live.bilibili.com/room/v3/area/getRoomList" +
            "?platform=web&parent_area_id=$parentId&area_id=${areaId.ifBlank { "0" }}" +
            "&sort_type=${areaSortType(sort)}&page=${p + 1}&page_size=${size.coerceIn(1, 30)}"
    }

    /**
     * 我关注的主播直播间。**2026-12-28 真打验过接口形状**：
     * `xlive/web-ucenter/user/following?page=&page_size=10&ignoreRecord=1&hit_ab=true`
     * 未登录回 `{"code":-101,"message":"账号未登录"}`；登录后 `data.list[]` 字段
     * `roomid/uid/uname/title/face/room_cover/area_name_v2/live_status`，另有 `data.totalPage`。
     * page_size 上限 10，这里按页翻到 totalPage（最多 10 页 / 100 个关注）。
     *
     * 没登录直接回空，不报错：本地关注表由上层兜着显示，站点列表只是补充。
     */
    override suspend fun followed(): List<LiveRoom> {
        if (!AuthHeaders.contains("https://www.bilibili.com", "SESSDATA")) {
            YLog.i(id, "关注列表跳过：B 站未登录")
            return emptyList()
        }
        val cookie = AuthHeaders.cookie("https://www.bilibili.com", cookieOrNull().orEmpty())
        val headers = mapOf(
            "User-Agent" to ua,
            "Referer" to "https://live.bilibili.com/",
            "Origin" to "https://live.bilibili.com",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to cookie,
        )
        val out = ArrayList<LiveRoom>()
        var page = 1
        while (page <= 10) {
            val url = "https://api.live.bilibili.com/xlive/web-ucenter/user/following" +
                "?page=$page&page_size=10&ignoreRecord=1&hit_ab=true"
            val root = runCatching {
                val body = Http.call(url, headers, raw = true) { it.body?.string().orEmpty() }
                AppJson.parseToJsonElement(body).jsonObject
            }.getOrElse { e ->
                YLog.w(id, "关注列表失败 page=$page ${e.javaClass.simpleName} ${e.message}")
                break
            }
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) {
                YLog.w(id, "关注列表 code=$code page=$page msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
                break
            }
            val data = root["data"] as? JsonObject ?: break
            val arr = data["list"] as? JsonArray ?: break
            out += arr.mapNotNull { parseFollowedRoom(it as? JsonObject ?: return@mapNotNull null) }
            val totalPage = data["totalPage"]?.jsonPrimitive?.intOrNull ?: page
            if (page >= totalPage || arr.isEmpty()) break
            page++
        }
        val distinct = out.distinctBy { it.id }
        YLog.i(id, "关注列表 -> ${distinct.size} 条（${page.coerceAtMost(10)} 页）")
        return distinct
    }

    /**
     * 站点侧关注 / 取关。`x/relation/modify` 的 `fid` 是**主播 uid**，不是房间号，
     * 所以先走 `room_init?id=` 把房间号换成 uid；接口要 wbi 签名（`WbiSign`），
     * `csrf` 取登录 Cookie 里的 `bili_jct`。act=1 关注、act=2 取关，`re_src=11`（直播页来源）。
     */
    override suspend fun setFollow(roomId: String, on: Boolean): Boolean {
        if (roomId.isBlank()) return false
        if (!AuthHeaders.contains("https://www.bilibili.com", "SESSDATA")) {
            YLog.i(id, "关注同步跳过：B 站未登录 room=$roomId")
            return false
        }
        val csrf = AuthHeaders.value("https://www.bilibili.com", "bili_jct")
        if (csrf.isNullOrBlank()) {
            YLog.w(id, "关注同步失败：登录 Cookie 里没有 bili_jct room=$roomId")
            return false
        }
        val cookie = AuthHeaders.cookie("https://www.bilibili.com", cookieOrNull().orEmpty())
        val headers = mapOf(
            "User-Agent" to ua,
            "Referer" to "https://live.bilibili.com/$roomId",
            "Origin" to "https://live.bilibili.com",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to cookie,
        )
        val uid = runCatching {
            val body = Http.call(
                "https://api.live.bilibili.com/room/v1/Room/room_init?id=$roomId",
                headers,
                raw = true,
            ) { it.body?.string().orEmpty() }
            val root = AppJson.parseToJsonElement(body).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) {
                YLog.w(id, "关注同步取 uid 失败 room=$roomId code=$code")
                null
            } else {
                (root["data"] as? JsonObject)?.get("uid")?.jsonPrimitive?.longOrNull
            }
        }.getOrElse { e ->
            YLog.w(id, "关注同步取 uid 异常 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            null
        }
        if (uid == null || uid <= 0L) return false

        val wbiKey = runCatching {
            WbiSign.key(
                mapOf(
                    "User-Agent" to ua,
                    "Referer" to "https://www.bilibili.com/",
                    "Cookie" to cookie,
                ),
            )
        }.getOrNull()
        val params = linkedMapOf(
            "fid" to uid.toString(),
            "act" to if (on) "1" else "2",
            "re_src" to "11",
            "csrf" to csrf,
        )
        val signed = WbiSign.signQuery(params, wbiKey)
        val form = signed.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val result = runCatching {
            val body = Http.call(
                "https://api.bilibili.com/x/relation/modify?$signed",
                headers,
                body = form,
                raw = true,
            ) { it.body?.string().orEmpty() }
            AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "关注同步失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return false
        }
        val code = result["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code == 0) {
            YLog.i(id, "${if (on) "关注" else "取关"}成功 room=$roomId uid=$uid")
            return true
        }
        YLog.w(
            id,
            "${if (on) "关注" else "取关"}失败 room=$roomId uid=$uid code=$code " +
                "msg=${result["message"]?.jsonPrimitive?.contentOrNull}",
        )
        return false
    }

    /**
     * 房间状态。`getRoomBaseInfo` 实测：单房 `data.by_room_ids` 按 canonical 房间号给
     * `live_status`（1=直播中，0=未开播，2=轮播）、`live_time`（`yyyy-MM-dd HH:mm:ss` 北京时间，
     * 未开播是 `0000-00-00 00:00:00`）和 `online`。`playurl_info` 不带人气，靠这条单独问。
     */
    override suspend fun state(roomId: String): LiveState? {
        if (roomId.isBlank()) return null
        val url = "https://api.live.bilibili.com/xlive/web-room/v1/index/getRoomBaseInfo" +
            "?room_ids=$roomId&req_biz=web_room"
        val root = runCatching { getJson(url, "https://live.bilibili.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "开播状态失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w(id, "开播状态 code=$code room=$roomId")
            return null
        }
        // 同上逐层判：`data` 或 `by_room_ids` 不是对象时以前会抛，状态查询挂了看起来像「取不到人气」
        val data = root["data"] as? JsonObject ?: return null
        val byRoom = data["by_room_ids"] as? JsonObject ?: return null
        val first = byRoom.values.firstOrNull() as? JsonObject ?: return null
        return parseRoomBase(first)
    }

    /**
     * 批量开播状态。**开播提醒 101 个关注房间就靠这一条**（以前逐个问，
     * 单房一次接口 + `api.bilibili.com` 240ms 慢档限速 ≈ 24 秒，切页面还会整批被取消）。
     *
     * 写法是实测出来的：`room_ids` 必须**重复 query 参数**，逗号分隔返回 `code=-400 请求错误`。
     * 2026-12-30 宿主机打：30 个 239ms / 50 个 267ms，`by_room_ids` 里的 key 就是请求里的房间号。
     * 注意返回条数**可能少于请求数**（房间不存在 / 被删就不返回），这些房间一律不塞进结果，
     * 否则会被上层当成「已下播」。
     */
    override suspend fun states(roomIds: List<String>): Map<String, LiveState> {
        val ids = roomIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, LiveState>()
        for (chunk in ids.chunked(STATE_BATCH)) {
            val url = "https://api.live.bilibili.com/xlive/web-room/v1/index/getRoomBaseInfo?" +
                chunk.joinToString("&") { "room_ids=$it" } + "&req_biz=web_room"
            val root = runCatching { getJson(url, "https://live.bilibili.com/${chunk.first()}") }.getOrElse { e ->
                // 取消是上层切页面，不该记成「失败」（以前一次刷 100 行 was cancelled）
                if (e is kotlinx.coroutines.CancellationException) throw e
                YLog.w(id, "批量开播状态失败 n=${chunk.size} ${e.javaClass.simpleName} ${e.message}")
                continue
            }
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) {
                YLog.w(id, "批量开播状态 code=$code n=${chunk.size}")
                continue
            }
            val byRoom = (root["data"] as? JsonObject)?.get("by_room_ids") as? JsonObject ?: continue
            for (rid in chunk) {
                val o = byRoom[rid] as? JsonObject ?: continue
                out[rid] = parseRoomBase(o)
            }
            YLog.i(id, "批量开播状态 ${chunk.size} 间 -> 拿到 ${out.size} 间")
        }
        return out
    }

    /** `live_status` 整数 → `ON`/`OFF`/`ROUND`，未知回空串 */
    internal fun statusOf(status: Int?): String = when (status) {
        1 -> LiveRoom.STATUS_ON
        0 -> LiveRoom.STATUS_OFF
        2 -> LiveRoom.STATUS_ROUND
        else -> ""
    }

    /**
     * `live_time` 字符串（北京时间 `yyyy-MM-dd HH:mm:ss`）→ epoch ms。
     * 未开播的 `0000-00-00 00:00:00` 和非法串都回 0。
     *
     * 实现挪到 [biliLiveTime]：历史弹幕的 `timeline` 是同一个格式，两处必须同一口径。
     */
    internal fun parseLiveTime(raw: String?): Long = biliLiveTime(raw)

    /** `by_room_ids` 里一条 → [LiveState] */
    internal fun parseRoomBase(o: JsonObject): LiveState {
        val status = statusOf(o["live_status"]?.jsonPrimitive?.intOrNull)
        val started = if (status == LiveRoom.STATUS_ON) {
            parseLiveTime(o["live_time"]?.jsonPrimitive?.contentOrNull)
        } else {
            0L
        }
        return LiveState(
            liveStatus = status,
            startedAt = started,
            online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    /** 关注列表接口一条：`roomid/uid/uname/title/face/room_cover/area_name_v2` */
    internal fun parseFollowedRoom(o: JsonObject): LiveRoom? {
        val roomId = (o["roomid"] ?: o["room_id"])?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        val status = statusOf(o["live_status"]?.jsonPrimitive?.intOrNull)
        val started = if (status == LiveRoom.STATUS_ON) {
            parseLiveTime(o["live_time"]?.let { (it as? JsonPrimitive)?.contentOrNull })
        } else {
            0L
        }
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = o["title"].str().stripTags(),
            anchor = o["uname"].str().stripTags(),
            avatar = o["face"].str().fixUrl(),
            cover = (o["room_cover"] ?: o["cover"]).str().fixUrl(),
            online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = (o["area_name_v2"] ?: o["area_name"] ?: o["areaName"]).str().stripTags(),
            sourceId = id,
            liveStatus = status,
            startedAt = started,
        )
    }

    internal fun mapLiveStatus(status: Int?): Boolean? = when (statusOf(status)) {
        LiveRoom.STATUS_ON -> true
        LiveRoom.STATUS_OFF, LiveRoom.STATUS_ROUND -> false
        else -> null
    }

    /**
     * 取流。**2026-12-28 用全参数真打验过，纠正 12-27 那条「url_info.base_url 全空、只有 FLV」的结论**：
     *
     * - 请求 `protocol=0,1&format=0,1,2&codec=0,1&qn=10000&platform=web&ptype=8&dolby=5` → `code=0/OK`，
     *   `stream[]` 同时给 `http_stream/flv` 和 `http_hls/ts|fmp4`。
     * - 路径**不在** `url_info[0].base_url`（那里只有 `host` / `extra` / `stream_ttl`），而是在
     *   `codec.base_url`；`format.master_url` 是空串，不是地址来源。
     * - 完整地址 = `url_info[0].host` + `codec.base_url` + `url_info[0].extra`，
     *   拼出来 715 字，裸 GET 回 200 + 真 `#EXTM3U`。**media3 能原生播，不需要 FLV 解码器**。
     * - `accept_qn` 实测 `[10000, 250]`（原画 / 流畅）。
     *
     * 选路优先级：`http_hls/ts/avc` → `http_hls/ts/hevc` → `http_hls/fmp4/avc` → 其余 hls → flv。
     * ts 比 fmp4 兼容性好，avc 比 hevc 兼容性好。拿不到 hls 就照实返回 flv，界面回落到网页。
     */
    override suspend fun play(roomId: String, quality: String): LivePlay? {
        if (roomId.isBlank()) return null
        val want = quality.toIntOrNull() ?: 10000
        val api = "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo" +
            "?room_id=$roomId&protocol=0,1&format=0,1,2&codec=0,1" +
            "&qn=$want&platform=web&ptype=8&dolby=5"
        val root = runCatching { getJson(api, "https://live.bilibili.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "取流失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w(
                id,
                "取流 code=$code room=$roomId msg=${root["message"]?.jsonPrimitive?.contentOrNull}" +
                    "（未开播/已下播也走这里）",
            )
            return null
        }
        // 字段用 as? 逐个收窄：`?.jsonObject` 遇到非对象的元素（`data` 回的是字符串/数组，
        // 或者轮播房把 `playurl_info` 给成 null/空串）会直接抛
        // `IllegalArgumentException: Element class ... is not a JsonObject`。
        // 0.24.25 真机日志里「取流 bilibili/10448205 抛错」就是这条，报出来像站点挂了，
        // 其实只是这个房间没给流。现在逐层判，缺哪层就照实说哪层。
        val data = root["data"] as? JsonObject ?: run {
            YLog.w(id, "取流 room=$roomId data 不是对象（${root["data"]?.let { it::class.simpleName }}），" +
                "常见于轮播/未开播房")
            return null
        }
        val playurl = ((data["playurl_info"] as? JsonObject)?.get("playurl") as? JsonObject) ?: run {
            YLog.i(id, "取流 room=$roomId 没有 playurl_info（未开播/轮播房本来就不给实时流）")
            return null
        }

        // 每个 (协议, 容器, 编码) 组合摊成候选，排完序取第一个有地址的
        val cands = ArrayList<Array<Any>>()
        val streams = playurl["stream"] as? JsonArray ?: return null
        for (s in streams) {
            val so = s as? JsonObject ?: continue
            val proto = so["protocol_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            for (f in (so["format"] as? JsonArray).orEmpty()) {
                val fo = f as? JsonObject ?: continue
                val fmt = fo["format_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                for (c in (fo["codec"] as? JsonArray).orEmpty()) {
                    val co = c as? JsonObject ?: continue
                    val base = co["base_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (base.isBlank()) continue
                    val ui = (co["url_info"] as? JsonArray)?.firstOrNull() as? JsonObject
                    val host = ui?.get("host")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val extra = ui?.get("extra")?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (host.isBlank()) continue
                    val codecName = co["codec_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val qn = co["current_qn"]?.jsonPrimitive?.intOrNull ?: want
                    // [协议, 容器, 编码, 地址, qn]
                    cands += arrayOf(proto, fmt, codecName, host + base + extra, qn)
                }
            }
        }
        if (cands.isEmpty()) {
            YLog.w(id, "取流无候选 room=$roomId（接口给的是空 stream）")
            return null
        }
        fun rank(c: Array<Any>): Int {
            val proto = c[0] as String
            val fmt = c[1] as String
            val codec = c[2] as String
            return when {
                proto == "http_hls" && fmt == "ts" && codec == "avc" -> 0
                proto == "http_hls" && fmt == "ts" -> 1
                proto == "http_hls" && fmt == "fmp4" && codec == "avc" -> 2
                proto == "http_hls" -> 3
                fmt == "flv" -> 5
                else -> 4
            }
        }
        val best = cands.minBy { rank(it) }
        val proto = best[0] as String
        val fmt = best[1] as String
        val codecName = best[2] as String
        val url = best[3] as String
        val qn = best[4] as Int
        val isHls = proto == "http_hls"

        // 档位表：accept_qn 里真有的才列（列了却切不过去更难受）
        val accept = HashSet<Int>()
        for (s in streams) {
            for (f in ((s as? JsonObject)?.get("format") as? JsonArray).orEmpty()) {
                for (c in ((f as? JsonObject)?.get("codec") as? JsonArray).orEmpty()) {
                    for (q in ((c as? JsonObject)?.get("accept_qn") as? JsonArray).orEmpty()) {
                        q.jsonPrimitive.intOrNull?.let { accept += it }
                    }
                }
            }
        }
        val qualities = (playurl["g_qn_desc"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val q = o["qn"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val desc = o["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (desc.isBlank() || (accept.isNotEmpty() && q !in accept)) null
            else LiveQuality(key = q.toString(), label = desc)
        }

        YLog.i(
            id,
            "取流 room=$roomId -> $proto/$fmt/$codecName qn=$qn 候选 ${cands.size} 条 " +
                "档位 ${qualities.joinToString { it.label }}",
        )
        return LivePlay(
            url = url,
            format = if (isHls) "hls" else "flv",
            quality = qualities.firstOrNull { it.key == qn.toString() }?.label.orEmpty(),
            qualities = qualities,
            line = "$fmt/$codecName",
            headers = PLAY_HEADERS,
        )
    }

    /**
     * 推荐流与搜索的字段名不完全一样，这里一次收齐：
     * 头像 `face`(推荐) / `uface`(搜索)；封面 `user_cover`(推荐) / `cover`(搜索)；
     * 分区 `areaName`(推荐) / `cate_name`(搜索，带高亮标签)。
     */
    private fun parseRoom(o: JsonObject, searchMode: Boolean = false): LiveRoom? {
        val roomId = o["roomid"]?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        val cover = (o["user_cover"] ?: o["cover"]).str().fixUrl()
        val systemCover = o["system_cover"].str().fixUrl()
        val watched = o["watched_show"]?.let { it as? JsonObject }
            ?.get("num")?.jsonPrimitive?.longOrNull ?: 0L
        val status = statusOf(o["live_status"]?.jsonPrimitive?.intOrNull)
        val started = if (status == LiveRoom.STATUS_ON) parseLiveTime(o["live_time"].str()) else 0L
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = o["title"].str().stripTags(),
            anchor = o["uname"].str().stripTags(),
            avatar = (o["face"] ?: o["uface"]).str().fixUrl(),
            cover = cover.ifBlank { systemCover },
            online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
            watched = watched,
            // 卡片第二格：B 站真给了「看过」，就画它；没给就整格不画，别画 —
            second = watched,
            secondKind = if (watched > 0L) LiveSecond.WATCHED else LiveSecond.NONE,
            area = (o["areaName"] ?: o["cate_name"]).str().stripTags(),
            sourceId = id,
            liveStatus = status,
            startedAt = started,
        ).takeIf { it.title.isNotBlank() || it.cover.isNotBlank() }
    }

    private fun JsonElement?.str(): String =
        (this as? JsonPrimitive)?.contentOrNull.orEmpty()

    /** `//i0.hdslb.com/...` → `https://i0.hdslb.com/...` */
    private fun String.fixUrl(): String = when {
        startsWith("//") -> "https:$this"
        startsWith("http") -> this
        isBlank() -> ""
        else -> this
    }

    /** 搜索里的 `cate_name` 长这样：`<em class="keyword">英雄</em>联盟` */
    private fun String.stripTags(): String = replace(Regex("<[^>]+>"), "").trim()

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")


/** 批量问开播状态时一次塞多少个房间。实测 50 个 267ms、30 个 239ms，30 留点余量 */
private val STATE_BATCH = 30

/** B 站直播 CDN 校验 Referer，缺了 m3u8/ts 直接 403 */
private val PLAY_HEADERS = mapOf(
    "User-Agent" to com.yanchi.music.core.bridge.HiddenShell.UA_ANDROID,
    "Referer" to "https://live.bilibili.com/",
)
}
