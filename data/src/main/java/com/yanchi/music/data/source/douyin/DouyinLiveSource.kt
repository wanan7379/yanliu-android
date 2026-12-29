package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LivePlay
import com.yanchi.music.data.source.LiveQuality
import com.yanchi.music.data.source.LiveSource
import com.yanchi.music.data.source.LiveState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 抖音直播源。
 *
 * **接口是 2026-12-29 在宿主机用真实登录态逐个打出来的**（样本 `feed_p1.json` / `enter_ok.json`，
 * 脱敏后放在交接包里），不是照抄文档：
 *
 * 1. 推荐流 `GET live.douyin.com/webcast/feed/`：裸打 400；**必须带一整套浏览器指纹参数**
 *    （`browser_name` / `os_name` / `screen_width` 那一组），齐了回 200 + `data[]` 20 条。
 *    **2026-12-29 重测（改掉「第 1 页起直接空」的老做法）**：同一套参数连打三次，
 *    回包 738 KB / 761 KB / 745 KB，三次的 `web_rid` 交集 **0**、并集 60 条 ——
 *    这是纯随机推荐、没有游标（回包里根本没有 `maxtime`），所以每一页都能要新的一批，
 *    只要本地认过谁、别把见过的推回去。见 [recommend] 的 `seen` 时间窗。
 * 2. 进房 `GET live.douyin.com/webcast/room/web/enter/`：`web_rid` 单参数能进，但
 *    **不带登录 Cookie 会回 200 空字节**（所以界面上要能优雅回落网页）；`a_bogus` 不是必需，
 *    带了反而空。
 * 3. 取流：`data.data[0].stream_url.hls_pull_url_map` 有 `FULL_HD1/HD1/SD1/SD2` 四档，
 *    m3u8 直接可达（`http`/`https` 都 200）。**探测 m3u8 时不能带整条登录 Cookie**
 *    （10 KB 的 Cookie 会被 CDN 回 `400 Request Header Or Cookie Too Large`），
 *    [LivePlay.headers] 里只放 UA + Referer，播放器按 host 注入 Cookie 时 CDN 域名不同也不会带。
 *
 * 不做：搜索、关注、分区、弹幕 —— 都没探到（弹幕是签名 WSS + protobuf + 风控，
 * 交接口径是「保持 null」）。这里保持父接口默认，不硬造。
 */
class DouyinLiveSource : LiveSource {

    /** 和视频源共用同一个内容源开关（`soda`），关掉抖音就视频和直播一起关 */
    override val id = DouyinSource.ID

    override val liveName = "抖音直播"

    override val nativePlay = true

    override fun webUrl(roomId: String): String = "https://live.douyin.com/$roomId"

    private companion object {
        /** 抓包与复放都用这条 Linux Chrome 指纹；换 UA 要和下面 `browser_*` 参数成套改 */
        const val UA = "Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

        /** 指纹参数：feed 与 enter 共用这一组，逐项都是实测「缺了就回空/400」的 */
        val FINGERPRINT = listOf(
            "aid" to "6383",
            "app_name" to "douyin_web",
            "live_id" to "1",
            "device_platform" to "web",
            "language" to "zh-CN",
            "enter_from" to "link_share",
            "cookie_enabled" to "true",
            "screen_width" to "1440",
            "screen_height" to "900",
            "browser_language" to "zh-CN",
            "browser_platform" to "Linux x86_64",
            "browser_name" to "Chrome",
            "browser_version" to "134.0.0.0",
            "os_name" to "Linux",
            "os_version" to "aarch64",
        )

        /** 档位顺序：界面按这个顺序列，选档时也按它回落 */
        val QUALITY_ORDER = listOf(
            "FULL_HD1" to "原画",
            "HD1" to "高清",
            "SD1" to "标清",
            "SD2" to "流畅",
        )
    }

    // ---------------- 推荐流 ----------------

    /** feed 的 URL。单测点：断言指纹参数齐、`action=load_more`、不带 `a_bogus` */
    internal fun feedUrl(): String {
        val q = buildList {
            addAll(FINGERPRINT)
            add("action" to "load_more")
            add("action_type" to "loadmore")
            add("custom_count" to "50")
            add("maxtime" to "0")
            add("channel" to "channel_pc_web")
            add("request_tag_from" to "web")
            add("need_map" to "1")
            add("liveid" to "1")
            add("is_draw" to "1")
            add("inner_from_drawer" to "0")
            add("enter_source" to "web_homepage_hot_web_live_card")
            add("source_key" to "web_homepage_hot_web_live_card")
            add("is_ssr" to "true")
        }
        return "https://live.douyin.com/webcast/feed/?" + q.joinToString("&") { "${it.first}=${enc(it.second)}" }
    }

    /** enter 的 URL。`web_rid` 是外部房间号；不带 `a_bogus`（实测带了反而空字节） */
    internal fun enterUrl(roomId: String): String {
        val q = buildList {
            addAll(FINGERPRINT)
            add("web_rid" to roomId)
            add("is_need_double_stream" to "false")
        }
        return "https://live.douyin.com/webcast/room/web/enter/?" +
            q.joinToString("&") { "${it.first}=${enc(it.second)}" }
    }

    /**
     * 已推回去过的房间：`web_rid -> 时间戳`。feed 是纯随机推荐（实测三连打交集 0），
     * 所以不做游标，只做**时间窗去重**：同一间房 10 分钟内不再出现，久了再露头不影响。
     * 中间层 `loadMore` 也会按 `sourceId:id` 去重，这里是第二道 —— 免得每次续页都白占位置。
     */
    private val seen = LinkedHashMap<String, Long>()

    /** 一次调用最多打几次 feed：全是被过滤过的（窗口内大批重复）时再要一批 */
    private val feedTries = 3

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        val want = size.coerceIn(1, 40)
        repeat(feedTries) { attempt ->
            val batch = fetchFeed(want)
            if (batch.isEmpty()) return emptyList()
            val fresh = freshOf(batch, System.currentTimeMillis())
            if (fresh.isNotEmpty() || attempt == feedTries - 1) {
                noteSeen(fresh.take(want), System.currentTimeMillis())
                YLog.i(id, "直播推荐 page=$page -> ${fresh.size} 条（本批 ${batch.size}，窗口内已见 ${seen.size}）")
                return fresh.take(want)
            }
            YLog.i(id, "直播推荐 page=$page：这一批 ${batch.size} 条都在 10 分钟窗口里，再要一批")
        }
        return emptyList()
    }

    private suspend fun fetchFeed(want: Int): List<LiveRoom> {
        val body = runCatching {
            Http.call(feedUrl(), headers("https://live.douyin.com/"), raw = true) { it.body.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "直播推荐请求失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
        if (root == null) {
            YLog.w(id, "直播推荐回包不是 JSON（${body.length} 字节，空 = 未登录或被风控）")
            return emptyList()
        }
        val code = root["status_code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w(id, "直播推荐 status_code=$code")
            return emptyList()
        }
        val arr = root["data"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { parseFeedRoom(it as? JsonObject ?: return@mapNotNull null) }
            .take(want)
    }

    /** 时间窗去重：先淘汰过期，再滤掉窗口里见过的。抽出来是为了单测，不碰网络 */
    internal fun freshOf(batch: List<LiveRoom>, now: Long, windowMs: Long = 600_000L): List<LiveRoom> {
        seen.entries.removeAll { now - it.value > windowMs }
        return batch.filter { seen[it.id] == null }
    }

    /** 记进时间窗：推回去过的房 10 分钟内不再出现 */
    internal fun noteSeen(rooms: List<LiveRoom>, now: Long) {
        rooms.forEach { seen[it.id] = now }
    }

    /** 单元测试用：清掉时间窗，免得上一个用例把 id 都占住 */
    internal fun clearSeen() = seen.clear()

    /** feed 一条 → [LiveRoom]。`web_rid` 才是对外房间号（`data.id_str` 是内部 id，不能拿去进房） */
    internal fun parseFeedRoom(item: JsonObject): LiveRoom? {
        val webRid = item.str("web_rid").orEmpty()
        if (webRid.isBlank()) return null
        val data = item["data"] as? JsonObject ?: return null
        val owner = data["owner"] as? JsonObject
        val title = data.str("title").orEmpty()
        val cover = data["cover"]?.let { firstUrl(it as? JsonObject) }.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = webRid,
            uid = owner?.str("id_str")?.toLongOrNull() ?: 0L,
            title = title,
            anchor = owner?.str("nickname").orEmpty(),
            avatar = owner?.get("avatar_thumb")?.let { firstUrl(it as? JsonObject) }.orEmpty(),
            cover = cover,
            online = onlineOf(data),
            // 没有可靠分区名（feed 里 area/category 全空），照实留空，不编一个「热门」
            area = "",
            sourceId = id,
            // feed 的 live_status/status 在在播样本里也是 0，**不能拿来判在播**，按约定留空
            liveStatus = "",
            startedAt = 0L,
        )
    }

    // ---------------- 进房 / 状态 / 取流 ----------------

    /**
     * enter 一次，回 `data.data[0]`（房间对象）。空 = 房间不存在 / 未登录回空字节 / 风控。
     * `data.data` 为空数组时也回 null —— 不拿空对象冒充「查到了」。
     */
    internal suspend fun enterRoom(roomId: String): JsonObject? {
        if (roomId.isBlank()) return null
        // 空字节/超时都重试一次：拿 0.24.21 的真机日志看，进房偶发「200 空字节」多半是风控瞬时抖动，
        // 隔 600ms 再打一次能过；重试还空才认「未登录或被风控」，界面走网页兜底。
        var lastErr = ""
        repeat(2) { attempt ->
            val body = runCatching {
                Http.call(enterUrl(roomId), headers("https://live.douyin.com/$roomId"), raw = true) {
                    it.body.string().orEmpty()
                }
            }.getOrElse { e ->
                lastErr = "${e.javaClass.simpleName} ${e.message}"
                ""
            }
            if (body.isBlank()) {
                YLog.w(id, "进房回空字节 room=$roomId（第 ${attempt + 1} 次${if (lastErr.isBlank()) "" else "，$lastErr"}）")
                kotlinx.coroutines.delay(600)
                return@repeat
            }
            return parseEnterBody(body, roomId)
        }
        YLog.w(id, "进房两次都空 room=$roomId（未登录或被风控，界面走网页兜底）")
        return null
    }

    private fun parseEnterBody(body: String, roomId: String): JsonObject? {
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
        if (root == null) {
            YLog.w(id, "进房回包不是 JSON room=$roomId（${body.length} 字节）")
            return null
        }
        val code = root["status_code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w(id, "进房 status_code=$code room=$roomId")
            return null
        }
        return parseEnterRoom(root)
    }

    /** enter 回包 → 房间对象。房间在 `data.data[0]`，**不是根 `data`**（踩过） */
    internal fun parseEnterRoom(root: JsonObject): JsonObject? {
        val inner = root["data"] as? JsonObject ?: return null
        val arr = inner["data"] as? JsonArray ?: return null
        return arr.firstOrNull() as? JsonObject
    }

    override suspend fun state(roomId: String): LiveState? {
        val room = enterRoom(roomId) ?: return null
        return stateOf(room).also { YLog.i(id, "房间状态 room=$roomId ${it.liveStatus} 人气 ${it.online}") }
    }

    /** `status`：2=在播、4=已下播/回放。样本里没有区分轮播的证据，所以 4 一律 OFF、其余留空 */
    internal fun stateOf(room: JsonObject): LiveState = LiveState(
        liveStatus = statusOf(room["status"]?.jsonPrimitive?.intOrNull),
        // enter 样本没有可靠的 create_time/开播时间字段，先留 0，不拿 user_count 之类的猜
        startedAt = 0L,
        online = onlineOf(room),
    )

    internal fun statusOf(status: Int?): String = when (status) {
        2 -> LiveRoom.STATUS_ON
        4 -> LiveRoom.STATUS_OFF
        else -> ""
    }

    /**
     * 人气：优先 `room_view_stats.display_value`（真数字），缺失时从 `user_count_str`（`"3000+"`）
     * 抠数字，再兜底 `stats.user_count_str`。三处都没有就 0 —— 显示 0 比编一个数诚实。
     */
    internal fun onlineOf(room: JsonObject): Long {
        val view = room["room_view_stats"] as? JsonObject
        val direct = view?.get("display_value")?.jsonPrimitive?.longOrNull ?: 0L
        if (direct > 0L) return direct
        return numberIn(room.str("user_count_str"))
            .takeIf { it > 0L }
            ?: numberIn((room["stats"] as? JsonObject)?.str("user_count_str"))
    }

    override suspend fun play(roomId: String, quality: String): LivePlay? {
        val room = enterRoom(roomId) ?: return null
        val status = room["status"]?.jsonPrimitive?.intOrNull
        if (status != 2) {
            YLog.i(id, "取流跳过 room=$roomId status=$status（未开播/回放，界面走网页兜底）")
            return null
        }
        val map = hlsMap(room)
        if (map.isEmpty()) {
            YLog.w(id, "取流无档位 room=$roomId（hls_pull_url_map 为空）")
            return null
        }
        val avail = QUALITY_ORDER.filter { map[it.first]?.isNotBlank() == true }
        // 只有 UA + Referer，**不带 Cookie**：CDN 上那条 10 KB 登录 Cookie 会被回 400
        val playHeaders = mapOf("User-Agent" to UA, "Referer" to "https://live.douyin.com/$roomId")
        // 选中档探测失败就按 QUALITY_ORDER 往下换：某一档 CDN 挂了不该整条房间都播不了
        val first = pickQuality(map, quality) ?: return null
        val order = listOf(first) + avail.filter { it.first != first.key }.mapNotNull { pickQuality(map, it.first) }
        var picked = first
        var ok = probe(first.url, playHeaders)
        if (!ok) {
            YLog.w(id, "取流探测失败 room=$roomId 档位=${first.label}（m3u8 不是 #EXTM3U），往下换档")
            for (next in order.drop(1)) {
                if (probe(next.url, playHeaders)) {
                    picked = next
                    ok = true
                    YLog.i(id, "取流换档成功 room=$roomId -> ${next.label}")
                    break
                }
                YLog.w(id, "取流探测失败 room=$roomId 档位=${next.label}")
            }
        }
        if (!ok) {
            YLog.w(id, "取流失败 room=$roomId：${order.size} 档全不通")
            return null
        }
        val url = picked.url
        YLog.i(id, "取流 room=$roomId -> ${picked.label}（${avail.size} 档可选）")
        return LivePlay(
            url = url,
            format = "hls",
            quality = picked.label,
            qualities = avail.map { LiveQuality(it.first, it.second) },
            line = "douyincdn",
            headers = playHeaders,
        )
    }

    /** 选中的档位。`key` 是站点原值（进日志），`label` 是界面文案 */
    internal data class Pick(val key: String, val label: String, val url: String)

    /**
     * 选档：请求的那档存在就用它，否则按 [QUALITY_ORDER] 取第一个存在的；`http://` 换成 `https://`
     * （实测两边都 200，但 App 里统一走 https，免得 cleartext 被拦）。
     */
    internal fun pickQuality(map: Map<String, String>, want: String): Pick? {
        val avail = QUALITY_ORDER.filter { map[it.first]?.isNotBlank() == true }
        val hit = avail.firstOrNull { it.first == want } ?: avail.firstOrNull() ?: return null
        val raw = map[hit.first].orEmpty()
        val url = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
        return Pick(hit.first, hit.second, url)
    }

    /** 探测一条 m3u8：只要正文以 `#EXTM3U` 开头。失败回 false，不抛 */
    private suspend fun probe(url: String, headers: Map<String, String>): Boolean = runCatching {
        val head = Http.call(url, headers, raw = true) { it.body.string().orEmpty().take(16) }
        head.startsWith("#EXTM3U")
    }.getOrDefault(false)

    /** `stream_url.hls_pull_url_map` → (档位 key, url)。空 map / 缺字段都回空 */
    internal fun hlsMap(room: JsonObject): Map<String, String> {
        val su = room["stream_url"] as? JsonObject ?: return emptyMap()
        val map = su["hls_pull_url_map"] as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, String>(4)
        for ((k, v) in map) {
            val url = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (url.isNotBlank()) out[k] = url
        }
        return out
    }

    // ---------------- 小工具 ----------------

    private fun headers(referer: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to referer,
        "Accept" to "application/json, text/plain, */*",
    )

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    /** `{"url_list":[...]}` 的第一条 */
    private fun firstUrl(o: JsonObject?): String =
        ((o?.get("url_list") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty()

    /** `"3000+"` / `"7万+"` / `"3620"` → 数字（`万` 乘 10000）。抠不出就 0 */
    internal fun numberIn(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return 0L
        val num = Regex("""\d+(\.\d+)?""").find(s)?.value?.toDoubleOrNull() ?: return 0L
        return if (s.contains("万")) (num * 10_000).toLong() else num.toLong()
    }

    private fun JsonObject.str(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull
}
