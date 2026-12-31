package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSort
import com.yanchi.music.data.model.LiveState
import com.yanchi.music.data.source.LiveSource
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 斗鱼直播。
 *
 * 1. 列表 `www.douyu.com/japi/weblist/apinc/allpage/6/<页码>`：裸 GET `error=0`，列表在 `data.rl`，
 *    **一页 40 条**。字段 `rid` 房间号 / `rn` 标题 / `nn` 主播 / `av` 头像 / `rs16` 封面 /
 *    `ol` 热度 / `c2name` 二级分类。第一段路径是分类 id，固定用 `6`（实测返回全站热门池），
 *    语义没有文档可对，只当「推荐」用，**别写进 [areas]**。
 * 2. 取流：`lapi/live/getH5Play/<房间号>`（**无 V1**）一律 `403 鉴权失败`、`betard/<房间号>` 的
 *    `video_url` 是 `null`（只有元信息）—— 这两条别再试。正路是 `POST lapi/live/getH5PlayV1/<rid>`，
 *    配 `wgapi/livenc/liveweb/websec/getEncryption?did=` 下发的 `key / rand_str / enc_time`，
 *    按站点自己 `web-encrypt` 包的 sign 现算 `auth`（见 [DouyuStream]）。
 *    **纯 HTTP 即可：不依赖登录态、不需要 WebView。**
 * 3. 分区树走移动端 `m.douyu.com/api/cate/list`（实测 code=0）：一级 10 个 / 二级 479 个，
 *    二级带 `shortName`（LOL、WZRY…）与 `count`。分区房间
 *    `m.douyu.com/api/room/list?type=<shortName>&page=<n>[&sort=hot]`：`page` 有效、
 *    `sort=hot` 有效（按热度降序）、**pageSize 无效（固定 8 条）**。
 *    字段 `rid` / `roomName` / `nickname` / `avatar` / `roomSrc` / `isLive` / **`hn`（"187.3万" 字符串）**。
 * 4. 搜索 `www.douyu.com/japi/search/api/searchShow?kw=&page=&pageSize=`：裸 curl 连发两次稳定
 *    `error=9 搜索过于频繁`（按 IP 限频），**带站方 Referer 请求就 200**；结果在 `data.relateShow`，
 *    `hot` 同为「426.4万」字符串。`getSearchRec` 只回联想词，不用。
 * 5. 批量状态（[states]）：没有批量接口（`rooms/getRoomsStatus` / `room/status` 全 404），
 *    只能逐条 `betard`；一条 ~23 KB，所以上限压到 12 条，见 [MAX_STATES]。
 */
class DouyuLiveSource : LiveSource {

    override val id = "douyu"
    override val liveName = "斗鱼直播"

    /** 取流已接通（`getH5PlayV1` + `auth` 现算，见 [DouyuStream]），网页只做兜底 */
    override fun webUrl(roomId: String): String = "https://www.douyu.com/$roomId"

    override val nativePlay = true

    /**
     * 直播弹幕。斗鱼是**匿名就能收**的（STT 明文 WSS，`danmuproxy` 8506），
     * 协议与实测样本见 [DouyuDanmaku]。
     */
    override fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? =
        if (roomId.isBlank()) null else DouyuDanmaku.flow(roomId)

    /**
     * 关注列表 / 关注·取关。接口与「为什么查走 OkHttp、改用页面」见 [DouyuFollow]。
     *
     * 登录态靠 App 内 WebView 那份 cookie（`HiddenShell.cookieOf`）；没登录时
     * [DouyuFollow.list] 回空、[setFollow] 回 false，界面按「未登录」提示，不假装成功。
     */
    override suspend fun followed(): List<LiveRoom> = DouyuFollow.list()

    override suspend fun setFollow(roomId: String, on: Boolean): Boolean =
        DouyuFollow.setFollow(roomId, on)

    /**
     * 发弹幕。**收和发是两台服务器**（`danmuproxy` 只收、`wsproxy` 才发），
     * 协议与「`vk` 只能由页面现造」的结论见 [DouyuChat]。
     *
     * 和 B 站一样给 `true`：输入条代表「这个源有发送能力」，而**登录态是发送那一刻才校验的**
     * （`DanmakuSendResult.Failed` 会把「去斗鱼页面登录」这种人话显示在输入条上方）。
     * 没登录就先把输入条藏掉的话，用户永远没机会触发一次去登录。
     */
    override val danmakuSendable: Boolean get() = true

    override val danmakuMaxLen: Int get() = DouyuDanmaku.MAX_LEN

    override suspend fun sendDanmaku(roomId: String, text: String): DanmakuSendResult =
        DouyuChat.send(roomId, text)

    /** 斗鱼列表接口一页固定 40 条 */
    private companion object {
        const val PER_PAGE = 40
        const val POOL = 6
        const val MEMO_MS = 120_000L
        /** 移动端分类表地址（实测 code=0，10 个一级 / 479 个二级） */
        const val MOBILE_CATE = "https://m.douyu.com/api/cate/list"
        /** 移动端分类房间：`type` 要 shortName（`LOL`/`WZRY`…），一页固定 8 条，`sort=hot` 实测生效 */
        const val MOBILE_LIST = "https://m.douyu.com/api/room/list"
        const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                "Mobile/15E148 Safari/604.1"
        /** 分类表 6 小时过期：站方一个月才动几次 */
        const val CATE_TTL_MS = 6 * 3600_000L
        /** 点一级分区时最多并几个二级（斗鱼没有「按一级拉全部」的接口） */
        const val CATE_MERGE = 3

        /**
         * 一次批量查状态最多问几个房间：`betard` 一条回包 ~23 KB（108 个字段，`video_url` 还是 null），
         * 关注轮询 2 分钟一轮，12 条 ≈ 280 KB 还能接受；再多就是替用户烧流量。
         */
        const val MAX_STATES = 12

        /** 斗鱼一级分区 -> B 站/虎牙的叫法。没列的留空，界面就按它自己的名字自成一组 */
        val GROUP_OF = mapOf(
            "网游竞技" to "网游",
            "单机热游" to "单机游戏",
            "手游休闲" to "手游",
            "娱乐天地" to "娱乐",
            "颜值" to "娱乐",
            "科技文化" to "知识",
            "语音互动" to "聊天室",
            "语音直播" to "聊天室",
            "赛车竞技" to "网游",
        )
    }

    private val pageMemo = HashMap<Int, Pair<Long, List<LiveRoom>>>()

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        if (size <= 0) return emptyList()
        val p = page.coerceAtLeast(0)
        val start = p * size
        val apiPage = start / PER_PAGE + 1
        val offset = start % PER_PAGE
        val all = loadPage(apiPage)
        if (all.isEmpty()) return emptyList()
        val from = offset.coerceAtMost(all.size)
        val to = (from + size).coerceAtMost(all.size)
        val slice = all.subList(from, to)
        YLog.i(id, "推荐 p=${p + 1} 接口页 $apiPage 偏移 $offset -> ${slice.size} 条")
        return slice
    }

    private suspend fun loadPage(apiPage: Int): List<LiveRoom> {
        val now = System.currentTimeMillis()
        pageMemo[apiPage]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val url = "https://www.douyu.com/japi/weblist/apinc/allpage/$POOL/$apiPage"
        val body = runCatching {
            Http.call(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://www.douyu.com/directory/all",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "列表失败 page=$apiPage ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "列表解析失败 page=$apiPage ${e.message}")
            return emptyList()
        }
        val err = root["error"]?.jsonPrimitive?.intOrNull ?: -1
        if (err != 0) {
            YLog.w(id, "列表 error=$err page=$apiPage msg=${root["msg"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["rl"] as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        pageMemo[apiPage] = now to rooms
        YLog.i(id, "列表接口页 $apiPage -> ${rooms.size} 条（pgcnt ${data["pgcnt"]?.jsonPrimitive?.intOrNull}）")
        return rooms
    }

    /**
     * 房间状态：`betard/<房间号>` 的 `room.show_status` 实测 1=在播、0=未开播、2=轮播，
     * `show_time` 是开播时间（秒）。betard 没有可靠的人气字段（实测无 ol/online/hot），
     * online 留 0。其它状态值当作查不到（null）。
     */
    override suspend fun state(roomId: String): LiveState? {
        if (roomId.isBlank()) return null
        val url = "https://www.douyu.com/betard/$roomId"
        val root = runCatching {
            val body = Http.call(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://www.douyu.com/$roomId",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "开播状态失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val room = root["room"] as? JsonObject ?: return null
        val st = parseBetardState(room)
        return if (st.liveStatus.isBlank() && st.online <= 0L) null else st
    }

    /**
     * 批量问开播状态。斗鱼没有「一次问多个房间」的 web 接口（`wgapi/.../rooms/getRoomsStatus`、
     * `wgapi/.../room/status` 都回 404，`japi/room/status` 回的是 HTML 兜底页），只能逐条 `betard`；
     * 它一条 ~23 KB，所以上限只给 [MAX_STATES] 条 —— 关注轮询 2 分钟一轮，串行问得完。
     * 并发打只会把 betard 打到限流（它本来就会对陌生 UA 回「提示信息」HTML）。
     * 查不到的房间不塞进返回值（契约：塞 false 等于报「他下播了」）。
     */
    override suspend fun states(roomIds: List<String>): Map<String, LiveState> {
        val ids = roomIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        if (ids.size > MAX_STATES) {
            YLog.w(id, "批量查状态被截断：来 ${ids.size} 个，只问前 $MAX_STATES 个")
        }
        val out = LinkedHashMap<String, LiveState>()
        for (rid in ids.take(MAX_STATES)) {
            val st = runCatching { state(rid) }.getOrNull() ?: continue
            out[rid] = st
        }
        return out
    }

    /**
     * 取一个能播的地址。
     *
     * [quality] 是 [LiveQuality.key]，斗鱼这边就是 `multirates` 里的 `rate` 值（`0` 原画、`2` 高清…）；
     * 空串 = 交给服务端挑默认档。切档只换 `rate`，key/`auth` 沿用同一份（`auth` 里不含 rate）。
     */
    override suspend fun play(roomId: String, quality: String): LivePlay? {
        if (roomId.isBlank()) return null
        val rate = quality.trim().toIntOrNull() ?: -1
        return DouyuStream.playUrl(id, roomId, rate)
    }

    /** `betard` 的 `room` 对象 → [LiveState] */
    internal fun parseBetardState(room: JsonObject): LiveState {
        val status = when (room["show_status"]?.jsonPrimitive?.intOrNull) {
            1 -> LiveRoom.STATUS_ON
            0 -> LiveRoom.STATUS_OFF
            2 -> LiveRoom.STATUS_ROUND
            else -> ""
        }
        val startSec = room["show_time"]?.jsonPrimitive?.longOrNull ?: 0L
        val started = if (status == LiveRoom.STATUS_ON && startSec > 0L) startSec * 1000L else 0L
        return LiveState(liveStatus = status, startedAt = started, online = 0L)
    }

    /** `data.rl` 一条：`rid` / `rn` / `nn` / `av` / `rs16` / `ol` / `c2name` */
    private fun parseRoom(o: JsonObject): LiveRoom? {
        val rid = o["rid"]?.jsonPrimitive?.longOrNull ?: return null
        if (rid <= 0L) return null
        val title = o["rn"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cover = o["rs16"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = rid.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = o["nn"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["av"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            online = o["ol"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = o["c2name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
        )
    }
    // ── 分区树 / 分区房间 / 搜索：都走移动端 `m.douyu.com/api/*`（web 那几条路不通，别再试） ──

    override val searchable = true
    override val hasAreas = true
    override val areaSorts = listOf(LiveSort.HOT)

    /** 分类表缓存：`cate2Id -> shortName`（拉分区房间要 shortName），顺带记二级下的房间数 */
    private var cateAt = 0L
    private var cateAreas: List<LiveArea> = emptyList()
    private val shortOf = HashMap<String, String>()
    private val countOf = HashMap<String, Int>()

    override suspend fun areas(): List<LiveArea> {
        val now = System.currentTimeMillis()
        if (cateAreas.isNotEmpty() && now - cateAt < CATE_TTL_MS) return cateAreas
        val body = runCatching {
            Http.call(
                MOBILE_CATE,
                mapOf(
                    "User-Agent" to MOBILE_UA,
                    "Referer" to "https://m.douyu.com/",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "分类表失败 ${e.javaClass.simpleName} ${e.message}")
            return cateAreas
        }
        val root = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "分类表解析失败 ${e.message}")
            return cateAreas
        }
        if ((root["code"]?.jsonPrimitive?.intOrNull ?: -1) != 0) {
            YLog.w(id, "分类表 code=${root["code"]?.jsonPrimitive?.contentOrNull}")
            return cateAreas
        }
        val data = root["data"] as? JsonObject ?: return cateAreas
        val c1 = data["cate1Info"] as? JsonArray ?: return cateAreas
        val c2 = data["cate2Info"] as? JsonArray ?: JsonArray(emptyList())
        val out = ArrayList<LiveArea>(c1.size + c2.size)
        shortOf.clear()
        countOf.clear()
        for (e in c1) {
            val o = e as? JsonObject ?: continue
            val pid = o["cate1Id"]?.jsonPrimitive?.contentOrNull ?: continue
            val name = o["cate1Name"]?.jsonPrimitive?.contentOrNull ?: continue
            out += LiveArea(
                id = pid, name = name, sourceId = id,
                // 一级按 B 站/虎牙的叫法归组，界面第一排 chip 才能一眼对上
                group = GROUP_OF[name] ?: "",
            )
        }
        for (e in c2) {
            val o = e as? JsonObject ?: continue
            val cid = o["cate2Id"]?.jsonPrimitive?.contentOrNull ?: continue
            val name = o["cate2Name"]?.jsonPrimitive?.contentOrNull ?: continue
            val pid = o["cate1Id"]?.jsonPrimitive?.contentOrNull ?: continue
            val short = o["shortName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (short.isNotBlank()) shortOf[cid] = short
            countOf[cid] = o["count"]?.jsonPrimitive?.intOrNull ?: 0
            out += LiveArea(id = cid, name = name, parentId = pid, sourceId = id)
        }
        cateAreas = out
        cateAt = now
        YLog.i(id, "分类表 一级 ${c1.size} / 二级 ${c2.size}（有 shortName ${shortOf.size}）")
        return out
    }

    /**
     * 分区房间。斗鱼只认二级分类的 shortName（`type=LOL`），所以点一级分区时并这个一级下
     * **房间数最多的 3 个二级** —— 站方没有「按一级拉全部」的接口，全并（最多 189 个二级）
     * 等于一轮 189 个请求，那是打站方。
     */
    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        if (shortOf.isEmpty()) areas()
        val targets: List<String> = if (areaId.isNotBlank()) {
            listOfNotNull(shortOf[areaId])
        } else {
            cateAreas.asSequence()
                .filter { it.parentId == parentId && shortOf.containsKey(it.id) }
                .sortedByDescending { countOf[it.id] ?: 0 }
                .take(CATE_MERGE)
                .mapNotNull { shortOf[it.id] }
                .toList()
        }
        if (targets.isEmpty()) {
            YLog.i(id, "分区 $parentId/$areaId 没有可用 shortName（分类表没拿到？）")
            return emptyList()
        }
        val out = ArrayList<LiveRoom>()
        for (short in targets) {
            if (out.size >= size) break
            out += mobileRooms(short, page, sort)
        }
        YLog.i(id, "分区 $parentId/${areaId.ifBlank { "全部" }}（$targets）p=${page + 1} -> ${out.size} 条")
        return out
    }

    private suspend fun mobileRooms(short: String, page: Int, sort: String): List<LiveRoom> {
        val q = LiveSort.HOT.takeIf { sort == it }?.let { "&sort=hot" }.orEmpty()
        val url = "$MOBILE_LIST?type=$short&page=${page + 1}&pageSize=$PER_PAGE$q"
        val body = runCatching {
            Http.call(
                url,
                mapOf(
                    "User-Agent" to MOBILE_UA,
                    "Referer" to "https://m.douyu.com/",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "分区房间失败 type=$short p=${page + 1} ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { return emptyList() }
        if ((root["code"]?.jsonPrimitive?.intOrNull ?: -1) != 0) {
            YLog.w(id, "分区房间 code=${root["code"]?.jsonPrimitive?.contentOrNull} type=$short")
            return emptyList()
        }
        val arr = (root["data"] as? JsonObject)?.get("list") as? JsonArray ?: return emptyList()
        return arr.mapNotNull { parseMobileRoom(it as? JsonObject ?: return@mapNotNull null) }
    }

    /**
     * 搜索直播间。`japi/search/api/searchShow` 要点：
     * - 裸 curl 连发两次回 `error=9 搜索过于频繁`（站方按 IP 限频），**带站方 Referer 请求就 200**；
     *   所以这里必须带 Referer，失败时如实打日志，不静默返回空。
     * - 结果在 `data.relateShow`，`hot` 是 `"426.4万"` 这种字符串，要自己换算。
     */
    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val url = "https://www.douyu.com/japi/search/api/searchShow" +
            "?kw=${java.net.URLEncoder.encode(kw, "UTF-8")}&page=${page + 1}&pageSize=${size.coerceIn(1, 30)}"
        val body = runCatching {
            Http.call(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://www.douyu.com/search/?kw=" + java.net.URLEncoder.encode(kw, "UTF-8"),
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "搜索失败 kw=$kw ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "搜索解析失败 kw=$kw ${e.message}")
            return emptyList()
        }
        val err = root["error"]?.jsonPrimitive?.intOrNull ?: -1
        if (err != 0) {
            val msg = root["msg"]?.jsonPrimitive?.contentOrNull.orEmpty()
            YLog.w(id, "搜索 error=$err msg=$msg kw=$kw（error=9 是站方按 IP 限频，不是没结果）")
            return emptyList()
        }
        val arr = (root["data"] as? JsonObject)?.get("relateShow") as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseSearchRoom(it as? JsonObject ?: return@mapNotNull null) }
        YLog.i(id, "搜索 kw=$kw p=${page + 1} -> ${rooms.size} 条")
        return rooms
    }

    /** 移动端 `data.list` 一条：`rid` / `roomName` / `nickname` / `avatar` / `roomSrc` / `hn` / `isLive` */
    private fun parseMobileRoom(o: JsonObject): LiveRoom? {
        val rid = o["rid"]?.jsonPrimitive?.longOrNull ?: return null
        if (rid <= 0L) return null
        val title = o["roomName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cover = o["roomSrc"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        val live = (o["isLive"]?.jsonPrimitive?.intOrNull ?: 1) == 1
        val cid = o["cate2Id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return LiveRoom(
            id = rid.toString(),
            title = title,
            anchor = o["nickname"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            // `hn` 是「187.3万」这种带单位的字符串 —— 这是斗鱼移动端唯一给得出来的人气
            online = hotValue(o["hn"]?.jsonPrimitive?.contentOrNull),
            area = cateAreas.firstOrNull { it.id == cid }?.name.orEmpty(),
            sourceId = id,
            liveStatus = if (live) LiveRoom.STATUS_ON else LiveRoom.STATUS_OFF,
        )
    }

    /** 搜索 `data.relateShow` 一条：`rid` / `roomName` / `nickName` / `avatar` / `roomSrc` / `cateName` / `hot` */
    private fun parseSearchRoom(o: JsonObject): LiveRoom? {
        val rid = o["rid"]?.jsonPrimitive?.longOrNull ?: return null
        if (rid <= 0L) return null
        val title = o["roomName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cover = o["roomSrc"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        val live = (o["isLive"]?.jsonPrimitive?.intOrNull ?: 1) == 1
        return LiveRoom(
            id = rid.toString(),
            title = title,
            anchor = o["nickName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            online = hotValue(o["hot"]?.jsonPrimitive?.contentOrNull),
            area = o["cateName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
            liveStatus = if (live) LiveRoom.STATUS_ON else LiveRoom.STATUS_OFF,
        )
    }

    /** 「426.4万」→ 4264000；「1.2亿」→ 120000000；纯数字原样。解析不出就 0（不编数） */
    internal fun hotValue(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return 0L
        val mult = when {
            s.endsWith("亿") -> 100_000_000.0
            s.endsWith("万") -> 10_000.0
            else -> 1.0
        }
        val num = s.removeSuffix("亿").removeSuffix("万").trim()
        val v = num.toDoubleOrNull() ?: return 0L
        return (v * mult).toLong()
    }
}

