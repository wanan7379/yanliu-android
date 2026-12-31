package com.yanchi.music.data.source.huya

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveRoom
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
 * 虎牙直播。
 *
 * 1. 推荐/全站列表 `www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0&page=N`：
 *    裸 GET 就 `code=200`（gzip 由 OkHttp 自己解），列表在 `data.datas`（不是 `data.list`），
 *    **一页固定 120 条**，`data.totalPage` = 56。
 * 2. 取流 `mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=<房间号>`：`data.liveStatus` 是
 *    `ON`/`OFF`；地址在 `data.stream.hls.multiLine[]`，每条给 `url` / `cdnType` / `webPriorityRate`。
 *    **线路质量不等于优先值**：实测 TX 50 分、HS 45 分、AL 5 分，但 TX 与 AL 全 403，
 *    只有 HS 回 200 + 真 `#EXTM3U`（http 与 https 都通）。所以按 `webPriorityRate` 降序**逐条探测**，
 *    不能只取第一条。flv 那条 `stream.flv.multiLine[]` 也 200，但 media3 不吃，
 *    只在 hls 全废时照实回给界面做回落判断。
 * 3. 分区：过滤参数是 **`gameId`**，不是 `tagAll` —— `&gameId=1&page=1` 的 120 条全是英雄联盟
 *    （`data.totalPage=2`）；`tagAll=0/1/2/3` 四种取值返回同一份 120 条混排（虚拟偶像/星秀/吃鸡混在一起），
 *    `tagId`/`area` 都不是分区维度。分区树在**页面**上：`/g_ol`(网游竞技)、`/g_pc`(单机热游)、
 *    `/g_yl`(娱乐天地)、`/g_sy`(手游休闲) 四个一级页，二级是
 *    `<li class="g-gameCard-item" data-gid="N" title="名字">`，`data-gid` 与 `gameId` 同值。
 *    这四个页的 `<title>` 全退化成同一句，一级名字**拿不到**，只能按页面路径固定。
 *    没有「整个一级分类混排」的接口，所以一级 chip 下选「全部」时这一段返回空，如实交给中间层。
 * 4. 搜索 `search.cdn.huya.com/?m=Search&do=getSearchContent&plt=m&uid=0&app=11&v=1&typ=-5&q=<kw>&rows=100&start=0`：
 *    裸 GET + Referer `https://m.huya.com/` 就回 JSON。`www.huya.com/cache.php?m=Search&do=searchResult`
 *    只回 23 KB 的 HTML 壳 —— **搜索走 search.cdn.huya.com，不是 www 那个 cache.php**。
 * 5. 关注（[followed] / [setFollow]）：虎牙的「订阅」是**我 → 主播 uid** 的关系，不是房间号，
 *    所以关注时先用 [presenterUid] 把房间号换成 `liveData.uid`，再打 `api.huya.com` 上的订阅接口。
 *    接口形状与未验证到哪一步，见 [HuyaFollow] 的类注释。
 * 6. 批量状态（[states]）：虎牙 web 没有一次问多个房间的接口，只能逐条 `profileRoom`
 *    —— 它一调约 2 KB，比抖音的进房轻得多，串行 40 条也就 80 KB。
 */
class HuyaLiveSource : LiveSource {

    override val id = "huya"
    override val liveName = "虎牙直播"
    override val nativePlay = true

    /**
     * 直播弹幕。虎牙是**匿名就能收**的：房间页 HTML 明文里有 `sFlvAntiCode`，
     * 拿 `wsSecret`/`wsTime` 纯 HTTP 连 `wsapi.huya.com`，订阅 `live:<主播uid>` 就能收。
     * 协议与实测样本见 [HuyaDanmaku]（含 `live:` 频道、`0x16` 弹幕帧）。
     */
    override fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? =
        if (roomId.isBlank()) null else HuyaDanmaku.flow(roomId)

    override fun webUrl(roomId: String): String = "https://www.huya.com/$roomId"

    /**
     * 关注列表 / 关注·取关。接口、验证到哪一步见 [HuyaFollow]。
     *
     * 登录态靠 App 内 WebView 那份 cookie；没登录时 [HuyaFollow.list] 回空、[setFollow] 回 false，
     * 界面按「未登录」提示，不假装成功。
     */
    override suspend fun followed(): List<LiveRoom> = HuyaFollow.list()

    override suspend fun setFollow(roomId: String, on: Boolean): Boolean {
        val uid = presenterUid(roomId)
        if (uid.isNullOrBlank()) {
            YLog.w(id, "关注跳过 room=$roomId：拿不到主播 uid（房间不存在 / 进房被风控）")
            return false
        }
        return HuyaFollow.setSubscribe(uid, on)
    }

    /**
     * 房间号 → 主播 uid。虎牙的订阅只认 uid，拿房间号打过去回「该主播不存在」。
     * `liveData.uid` 实测有值（`11342412` → `1394575534`）。
     */
    internal suspend fun presenterUid(roomId: String): String? {
        if (roomId.isBlank()) return null
        val url = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=$roomId"
        val root = runCatching { getJson(url, "https://www.huya.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "换 uid 失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val data = root["data"] as? JsonObject ?: return null
        val uid = (data["liveData"] as? JsonObject)?.get("uid")?.jsonPrimitive?.contentOrNull.orEmpty()
        return uid.takeIf { it.isNotBlank() && it != "0" }
    }

    /**
     * 发弹幕：**页面代发**（自己拼 Tars 包要重写 JCE 编码器，见 [HuyaChat] 类注释）。
     *
     * 可发性给 `true`：能力是有的，登录态在发的那一刻由页面校验，
     * 失败原因通过 [DanmakuSendResult.Failed] 显示在输入条上，不假装成功。
     */
    override val danmakuSendable: Boolean get() = true

    /** 站点输入框没测出硬上限，先按本站弹幕单包上限 60 收，别让超长正文把帧撑坏 */
    override val danmakuMaxLen: Int get() = 60

    override suspend fun sendDanmaku(roomId: String, text: String): DanmakuSendResult =
        HuyaChat.send(roomId, text)

    /** 接口一页固定 120 条，这里按 size 切片，别把 120 条一次性塞给界面 */
    private companion object {
        const val PER_PAGE = 120
        const val MEMO_MS = 120_000L

        /** 一次批量查状态最多问几个房间：`profileRoom` 一调约 2 KB，串行 40 条 ≈ 80 KB */
        const val MAX_STATES = 40

        /** 虎牙一级分类页：路径尾 / 界面名 / 跨源归并组 */
        val TOP_PAGES = listOf(
            Triple("g_ol", "网游竞技", "网游"),
            Triple("g_sy", "手游休闲", "手游"),
            Triple("g_pc", "单机热游", "单机游戏"),
            Triple("g_yl", "娱乐天地", "娱乐"),
        )

        /** 二级游戏卡：`<li class="g-gameCard-item" data-gid="1" title="英雄联盟">` */
        val GAME_CARD =
            Regex("""<li[^>]*class="g-gameCard-item"[^>]*data-gid="(\d+)"[^>]*title="([^"]*)["]""")
    }

    private val pageMemo = HashMap<Int, Pair<Long, List<LiveRoom>>>()
    private val gameMemo = HashMap<String, Pair<Long, List<LiveRoom>>>()
    private val searchMemo = HashMap<String, Pair<Long, List<LiveRoom>>>()

    private suspend fun getJson(url: String, referer: String): JsonObject {
        val body = Http.call(
            url,
            mapOf(
                "User-Agent" to Http.UA,
                "Referer" to referer,
                "Accept" to "application/json, text/plain, */*",
            ),
        ) { it.body?.string().orEmpty() }
        return com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
    }

    /**
     * 分区树。一级只有 4 个（页面路径固定），二级从页面卡片里正则取。
     * `group` 是**跨源归并组**：让界面把「网游」「网游竞技」并成同一个 chip。
     */
    override val searchable = true
    override val hasAreas = true

    override suspend fun areas(): List<LiveArea> {
        val out = ArrayList<LiveArea>()
        for ((path, topName, group) in TOP_PAGES) {
            val html = runCatching {
                Http.call(
                    "https://www.huya.com/$path",
                    mapOf("User-Agent" to Http.UA, "Referer" to "https://www.huya.com/"),
                ) { it.body?.string().orEmpty() }
            }.getOrElse { e ->
                YLog.w(id, "分区页 $path 失败 ${e.javaClass.simpleName} ${e.message}")
                continue
            }
            if (html.isBlank()) {
                YLog.w(id, "分区页 $path 空")
                continue
            }
            val kids = GAME_CARD.findAll(html)
                .mapNotNull { m ->
                    val gid = m.groupValues[1].trim()
                    val gname = m.groupValues[2].trim()
                    if (gid.isBlank() || gname.isBlank()) null else gid to gname
                }
                .distinctBy { it.first }
                .toList()
            if (kids.isEmpty()) {
                YLog.w(id, "分区页 $path 没解析到游戏卡（页面结构可能变了）")
                continue
            }
            out += LiveArea(id = path, name = topName, sourceId = id, group = group)
            for ((gid, gname) in kids) {
                out += LiveArea(
                    id = gid, name = gname, parentId = path, parentName = topName,
                    sourceId = id, group = group,
                )
            }
            YLog.i(id, "分区页 $path -> ${kids.size} 个二级")
        }
        return out
    }

    /**
     * 分区取房间。**只认 gameId 维度**：`areaId` 空（＝一级下的「全部」）时虎牙没有对应接口，返回空。
     * 排序参数没探到，`sort` 忽略，保持站点默认（不硬造人气/最新）。
     */
    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        if (areaId.isBlank() || size <= 0) {
            YLog.i(id, "分区 parent=$parentId area=(全部) 虎牙无整类混排接口，交回空")
            return emptyList()
        }
        val p = page.coerceAtLeast(0)
        val start = p * size
        val apiPage = start / PER_PAGE + 1
        val offset = start % PER_PAGE
        val all = loadGamePage(areaId, apiPage)
        if (all.isEmpty()) return emptyList()
        val from = offset.coerceAtMost(all.size)
        val to = (from + size).coerceAtMost(all.size)
        val slice = all.subList(from, to)
        YLog.i(id, "分区 area=$areaId p=${p + 1} 接口页 $apiPage 偏移 $offset -> ${slice.size} 条")
        return slice
    }

    /** 分区页拉一页（gameId 维度），同样记 2 分钟 */
    private suspend fun loadGamePage(gameId: String, apiPage: Int): List<LiveRoom> {
        val key = "g$gameId-$apiPage"
        val now = System.currentTimeMillis()
        gameMemo[key]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val url = "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage" +
            "&gameId=$gameId&page=$apiPage"
        val root = runCatching { getJson(url, "https://www.huya.com/g/$gameId") }.getOrElse { e ->
            YLog.w(id, "分区列表失败 game=$gameId page=$apiPage ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["status"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 200) {
            YLog.w(id, "分区列表 status=$code game=$gameId page=$apiPage")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["datas"] as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        gameMemo[key] = now to rooms
        YLog.i(id, "分区接口 game=$gameId page=$apiPage -> ${rooms.size} 条（totalPage ${data["totalPage"]?.jsonPrimitive?.intOrNull}）")
        return rooms
    }

    /**
     * 搜索直播间。分组口径：`response.<type>.docs`，`3` = 直播间、`1` = 专区/游戏、`122` = 视频，
     * 这里只收 `3`。可播性已验：拿第一条 `room_id=883174` 走 [play] 直接出 m3u8。
     *
     * `start` 实测无效（`start=30` 仍从第一条回），所以一次要 100 条、本地按 `page*size` 切片；
     * 切到尽头返回空，让中间层把这个源记为到底。
     */
    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val kw = keyword.trim()
        if (kw.isEmpty() || size <= 0) return emptyList()
        val all = loadSearch(kw)
        if (all.isEmpty()) return emptyList()
        val from = (page.coerceAtLeast(0) * size).coerceAtMost(all.size)
        val to = (from + size).coerceAtMost(all.size)
        if (from >= to) return emptyList()
        val slice = all.subList(from, to)
        YLog.i(id, "搜索「$kw」本地切片 p=${page + 1} $from..$to -> ${slice.size} 条（池 ${all.size}）")
        return slice
    }

    /** 搜索一次取整池，按关键词记 2 分钟：翻页不重复打接口 */
    private suspend fun loadSearch(kw: String): List<LiveRoom> {
        val key = "s:$kw"
        val now = System.currentTimeMillis()
        searchMemo[key]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val q = java.net.URLEncoder.encode(kw, "UTF-8")
        val url = "https://search.cdn.huya.com/?m=Search&do=getSearchContent" +
            "&plt=m&uid=0&app=11&v=1&typ=-5&q=$q&rows=100&start=0"
        val root = runCatching { getJson(url, "https://m.huya.com/") }.getOrElse { e ->
            YLog.w(id, "搜索失败「$kw」 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val docs = ((root["response"] as? JsonObject)?.get("3") as? JsonObject)
            ?.get("docs") as? JsonArray ?: run {
            YLog.w(id, "搜索「$kw」没有 response.3.docs（接口形状变了）")
            return emptyList()
        }
        val rooms = docs.mapNotNull { parseSearchRoom(it as? JsonObject ?: return@mapNotNull null) }
        searchMemo[key] = now to rooms
        YLog.i(id, "搜索「$kw」接口 ${docs.size} 条 -> 收下 ${rooms.size} 个直播间")
        return rooms
    }

    /** 搜索条目 → [LiveRoom]。`game_roomName` 实测空，标题回落 `game_introduction`，再回落「<分区> 直播」 */
    internal fun parseSearchRoom(o: JsonObject): LiveRoom? {
        val roomId = o["room_id"]?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        val area = o["gameName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val anchor = o["game_nick"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = o["game_roomName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            .ifBlank { o["game_introduction"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            .ifBlank { if (area.isBlank()) "虎牙直播" else "$area 直播" }
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = anchor,
            // 搜索结果只给 180×135 的小头像当封面，没有 `screenshot`：照样用，别去补一次房间详情
            cover = o["game_imgUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["game_imgUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            online = o["game_total_count"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = area,
            sourceId = id,
            // 搜索接口只回在播房
            liveStatus = LiveRoom.STATUS_ON,
        )
    }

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

    /** 拉接口某一页并记住 2 分钟：切 size 时别重复打同一个接口 */
    private suspend fun loadPage(apiPage: Int): List<LiveRoom> {
        val now = System.currentTimeMillis()
        pageMemo[apiPage]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val url = "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage" +
            "&tagAll=0&page=$apiPage"
        val root = runCatching { getJson(url, "https://www.huya.com/") }.getOrElse { e ->
            YLog.w(id, "列表失败 page=$apiPage ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["status"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 200) {
            YLog.w(id, "列表 status=$code page=$apiPage")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["datas"] as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        pageMemo[apiPage] = now to rooms
        YLog.i(id, "列表接口页 $apiPage -> ${rooms.size} 条（totalPage ${data["totalPage"]?.jsonPrimitive?.intOrNull}）")
        return rooms
    }

    /**
     * 房间状态：`profileRoom` 的 `data.liveStatus` 实测只有 `ON`/`OFF`；
     * 开播时间在 `data.liveData.startTime`（秒），人气在 `data.liveData.totalCount`。
     * 其它状态值当作查不到（空串），别硬猜成未开播。
     */
    override suspend fun state(roomId: String): LiveState? {
        if (roomId.isBlank()) return null
        val url = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=$roomId"
        val root = runCatching { getJson(url, "https://www.huya.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "开播状态失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val data = root["data"] as? JsonObject ?: return null
        val st = parseProfileState(data)
        return if (st.liveStatus.isBlank() && st.online <= 0L) null else st
    }

    /** `profileRoom` 的 `data`（或 `liveData`）→ [LiveState] */
    internal fun parseProfileState(o: JsonObject): LiveState {
        val status = when (o["liveStatus"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()) {
            "ON" -> LiveRoom.STATUS_ON
            "OFF" -> LiveRoom.STATUS_OFF
            else -> ""
        }
        val live = o["liveData"] as? JsonObject
        val startSec = live?.get("startTime")?.jsonPrimitive?.longOrNull
            ?: o["startTime"]?.jsonPrimitive?.longOrNull ?: 0L
        val started = if (status == LiveRoom.STATUS_ON && startSec > 0L) startSec * 1000L else 0L
        val online = live?.get("totalCount")?.jsonPrimitive?.longOrNull
            ?: o["totalCount"]?.jsonPrimitive?.longOrNull
            ?: o["userCount"]?.jsonPrimitive?.longOrNull ?: 0L
        return LiveState(liveStatus = status, startedAt = started, online = online)
    }

    /**
     * 批量问开播状态。虎牙 web 没有「一次问多个房间」的接口（`multiProfileRoom` 这类服务名
     * 在 `fw.huya.com/dispatch` 上回 1004 没注册），只能逐条 `profileRoom`；好在它一调约 2 KB，
     * 串行问 [MAX_STATES] 条也就 80 KB —— 并发打只会把 mp.huya.com 打到限流，慢一点但问得到。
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
     * 取流。拿不到 hls 返回 null，界面回落站方网页；**不返回 flv**，
     * 因为 media3 不支持 FLV，返回了只会让界面以为能播然后黑屏。
     */
    override suspend fun play(roomId: String, quality: String): LivePlay? {
        if (roomId.isBlank()) return null
        val url = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=$roomId"
        val root = runCatching { getJson(url, "https://www.huya.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "取流失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val data = root["data"] as? JsonObject ?: return null
        val live = data["liveStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (live != "ON") {
            YLog.i(id, "取流跳过 room=$roomId liveStatus=$live（未开播）")
            return null
        }
        val stream = data["stream"] as? JsonObject ?: return null
        val hls = stream["hls"] as? JsonObject ?: return null
        val lines = (hls["multiLine"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { o ->
                Triple(
                    o["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["cdnType"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["webPriorityRate"]?.jsonPrimitive?.intOrNull ?: 0,
                )
            }
            .filter { it.first.isNotBlank() }
            .sortedByDescending { it.third }

        val failures = ArrayList<String>(lines.size)
        for ((lineUrl, cdn, rate) in lines) {
            // 域名实测 https 与 http 同结果，统一走 https，少一个明文依赖
            val u = if (lineUrl.startsWith("http://")) "https://" + lineUrl.removePrefix("http://") else lineUrl
            val probe = probeLine(u)
            if (probe.playable) {
                YLog.i(id, "取流 room=$roomId 线路 $cdn($rate) 通过 ${probe.explain()}")
                return LivePlay(
                    url = u,
                    format = "hls",
                    line = "hls-$cdn",
                    headers = PLAY_HEADERS,
                )
            }
            failures += "$cdn($rate) ${probe.explain()}"
            YLog.i(id, "取流 room=$roomId 线路 $cdn($rate) 不通：${probe.explain()}，试下一条")
        }
        YLog.w(
            id,
            "取流 room=$roomId hls 线路全不通（${lines.size} 条）" +
                if (failures.isEmpty()) "：接口一条线路都没给" else "：${failures.joinToString("；")}",
        )
        return null
    }

    /** 一条线路的探测结果：不只是通过/不通过，还要说清是怎么不通过的（L15） */
    internal data class LineProbe(
        val code: Int,
        val playable: Boolean,
        val detail: String = "",
    ) {
        /** 日志口径：`HTTP 403` / `HTTP 200 但不是 m3u8（812 字节 …）` / `TimeoutException …` */
        fun explain(): String = when {
            code <= 0 && detail.isNotBlank() -> detail
            playable -> "HTTP $code"
            code == 200 -> "HTTP 200 但不是 m3u8（${detail.ifBlank { "0 字节" }}）"
            else -> "HTTP $code${if (detail.isBlank()) "" else " $detail"}"
        }
    }

    /** m3u8 只有 1 KB 左右，整段读下来看签名头，不用 Range */
    private suspend fun probeLine(u: String): LineProbe = runCatching {
        Http.call(
            u,
            mapOf("User-Agent" to Http.UA, "Referer" to "https://www.huya.com/"),
        ) { resp ->
            val text = resp.body?.string().orEmpty()
            val ok = resp.isSuccessful && (text.startsWith("#EXTM3U") || text.contains("#EXTM3U"))
            LineProbe(
                code = resp.code,
                playable = ok,
                detail = if (ok) "" else "${text.length} 字节 ${text.take(40).replace('\n', ' ')}".trim(),
            )
        }
    }.getOrElse { e ->
        LineProbe(code = 0, playable = false, detail = "${e.javaClass.simpleName} ${e.message}".trim())
    }

    /**
     * `data.datas` 一条的结构：`profileRoom` 房间号、`nick` 主播名、`avatar180` 头像、`screenshot` 封面、
     * `roomName` 常常是空串要用 `introduction`、`totalCount` 人气、`gameFullName` 分区名。
     */
    private fun parseRoom(o: JsonObject): LiveRoom? {
        val roomId = o["profileRoom"]?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        // 分区接口（gameId 维度）**不返回 roomName**，只有主播简介 introduction；
        // 再兜一层 gameFullName，保证卡片标题永远不为空
        val title = o["roomName"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank {
            o["introduction"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }.ifBlank {
            o["gameFullName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        val cover = o["screenshot"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = o["nick"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["avatar180"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            // 虎牙的 totalCount 是「人气」，口径和 B 站 online 不同，只用来排序和展示
            online = o["totalCount"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = o["gameFullName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
        )
    }

/** 虎牙 CDN（hs/tx.hls.huya.com）校验 Referer + UA，缺一样就 403 */
private val PLAY_HEADERS = mapOf(
    "User-Agent" to com.yanchi.music.core.bridge.HiddenShell.UA_ANDROID,
    "Referer" to "https://www.huya.com/",
)
}
