package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveQuality
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveState
import com.yanchi.music.data.source.LiveSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 抖音直播源。
 *
 * 1. 推荐流 `GET live.douyin.com/webcast/feed/`：裸打 400，**必须带一整套浏览器指纹参数**
 *    （`browser_name` / `os_name` / `screen_width` 那一组），齐了回 200 + `data[]` 20 条。
 *    回包里没有 `maxtime`，是纯随机推荐、没有游标（连打三次 `web_rid` 交集 0），
 *    所以每页都能要新的一批，只在本地按 [recommend] 的 `seen` 时间窗去重。
 * 2. 进房 `GET live.douyin.com/webcast/room/web/enter/`：`web_rid` 单参数能进，但
 *    **2027-01-01 复测带真登录 Cookie 也回 200 空字节**（68 个 douyin cookie、UA 与 Cookie 一致、
 *    换三间房都一样）—— 这条接口现在要 `a_bogus`/`msToken`。所以 [enterRoom] 改成
 *    「先试接口、空了读房间页 SSR」，页面那份房间对象与接口同构，见 [DouyinRoomPage]。
 *    登录态失效也是 200 空字节 —— 别归因成「房间不存在」。
 * 3. 取流：`data.data[0].stream_url` 里 `hls_pull_url_map` 有 `FULL_HD1/HD1/SD1/SD2` 四档，
 *    `flv_pull_url` 是同一批档位的 FLV 线路。先按档位探 HLS，不通再探 FLV —— 某条 CDN 挂了
 *    不该整条房间都播不了。**探测 m3u8 时不能带整条登录 Cookie**（10 KB 的 Cookie 会被 CDN 回
 *    `400 Request Header Or Cookie Too Large`），[LivePlay.headers] 只放 UA + Referer。
 * 4. 分区（[areas] / [areaRooms]）：首屏走 `categorynew` 分区页的 SSR，不碰进不去的
 *    `webcast/web/partition/detail/header/`（页面自己也回 10011），见 [DouyinCategory]；
 *    第 1 页起走 `/webcast/web/partition/detail/room/`，借页面现签、参数变体见 [partitionVariants]。
 * 5. 搜索（[search]）：`/aweme/v1/web/live/search/` **只能由页面自己的 XHR 发**（页面外裸放只回
 *    543 字节 `verify_check`），走 [DyXhr] 借 `live.douyin.com/category/4_101` 现签。
 * 6. 弹幕（[danmakuFlow]）：ws 认的是**内部 room id**（`data.data[0].id_str`），不是 `web_rid`；
 *    签名与帧格式见 [DouyinDanmaku] / [DouyinProto]。
 *
 * 不做：关注、发弹幕。
 *
 * 关注（`followed` / `setFollow`）留空，用本地关注表。2027-01-02 用导出的 App 登录态
 * （68 个 `www.douyin.com` cookie，含 `sessionid`，不含 `msToken`/`a_bogus`）复测
 * `GET /webcast/web/feed/follow/`：回 `200 / 142 B / status_code:10011`
 * （`{"data":{"message":"Request params error"}}`）。**带不带登录态都是这个码**，所以卡的是
 * 签名而不是登录；纯 OkHttp 无解，只剩 [DyXhr] 借页面现签一条路，而那条路要一份真机回包
 * 才能定抽取器（关注流的条目形状没有样本，猜不得）。发弹幕同理：要登录 + 签名 + 风控，收益低。
 */
class DouyinLiveSource : LiveSource {

    /** 和视频源共用同一个内容源开关（`soda`），关掉抖音就视频和直播一起关 */
    override val id = DouyinSource.ID

    override val liveName = "抖音直播"

    override val nativePlay = true

    /** 一级 8 个分区（走 `categorynew` 页面 SSR）；二级拿不到，见 [DouyinCategory] 的注释 */
    override val hasAreas = true

    /** 可搜：借 `live.douyin.com/category/4_101` 的页面现签打 `live/search` */
    override val searchable = true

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

        /**
         * 抓分区页用的 UA：桌面 Chrome。**不要换成 App 内核的 WebView UA** ——
         * 分区页的 SSR 按 UA 分支渲染，桌面 Chrome 拿到整页（1.6 MB、含 roomsData），移动 UA 只有壳页。
         */
        const val PAGE_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** 分区树 / 分区首屏的缓存时长。分区结构一天也变不了一次，6 小时够保守 */
        const val AREA_TTL = 6 * 3600_000L

        /** 一次批量查状态最多问几个房间（进房接口逐个问，太多就是自找风控） */
        const val MAX_STATES = 40

        /**
         * 搜索撑签名的宿主页。
         *
         * **不能用 `www.douyin.com/search/<kw>`**：那个页面一律撞验证码（8542 字节中间页，
         * 桌面 UA / 移动 UA / 关 webdriver 都一样）。`live.douyin.com/category/4_101` 是这个站少数
         * 「整页放行」的入口，页面自身的 `sdk-glue` 在那儿会包 XHR，借它发 live/search 才有签名。
         */
        const val SEARCH_PAGE = "https://live.douyin.com/category/4_101"
    }

    // ---------------- 分区 ----------------

    /** 一级分区树缓存（`时间戳 to 树`） */
    private var topCache: Pair<Long, List<LiveArea>>? = null

    /** 各一级分区首屏房间缓存：`4_103 -> (时间戳, 15 条)` */
    private val areaCache = LinkedHashMap<String, Pair<Long, List<LiveRoom>>>()

    override suspend fun areas(): List<LiveArea> {
        topCache?.let { (at, list) ->
            if (System.currentTimeMillis() - at < AREA_TTL) return list
        }
        val html = categoryPage("${DouyinCategory.BASE}/")
        if (html.isBlank()) {
            YLog.w(id, "分区树：首页 HTML 没拿到，沿用缓存 ${topCache?.second?.size ?: 0} 个")
            return topCache?.second.orEmpty()
        }
        val tops = DouyinCategory.tops(html)
        if (tops.isEmpty()) {
            YLog.w(id, "分区树解析为空（HTML ${html.length} 字节，可能拿到壳页）")
            return topCache?.second.orEmpty()
        }
        topCache = System.currentTimeMillis() to tops
        YLog.i(id, "分区树 ${tops.size} 个：${tops.joinToString("/") { it.name }}")
        return tops
    }

    /**
     * 分区房间。
     *
     * - 第 0 页走分区页 SSR（固定 15 条），见 [DouyinCategory]；
     * - 第 1 页起走页面「查看更多」那个接口 `/webcast/web/partition/detail/room/`，借 [DyXhr] 现签。
     *   页面外裸打回 `status_code:0` + `data.room:[]`（签名没问题、是参数不对），而 web 端这套参数
     *   有三四种历史写法，**没有一份真机样本能定稿** —— 所以按 [partitionVariants] 顺序试，谁先回
     *   房间就记住谁。全试都不回就回空，中间层当「到底」，不拿假房间凑页。
     */
    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        val raw = parentId.ifBlank { areaId }
        if (raw.isBlank()) return emptyList()
        val key = DouyinCategory.pathOf(raw)
        if (page > 0) return pagedRooms(key, page, size)
        areaCache[key]?.let { (at, list) ->
            if (System.currentTimeMillis() - at < AREA_TTL) return list
        }
        val html = categoryPage(DouyinCategory.pageUrl(key))
        if (html.isBlank()) {
            YLog.w(id, "分区 $key：页面没拿到，沿用缓存 ${areaCache[key]?.second?.size ?: 0} 条")
            return areaCache[key]?.second.orEmpty()
        }
        val rooms = DouyinCategory.rooms(html, id)
        if (rooms.isEmpty()) {
            YLog.w(id, "分区 $key 解析为空（HTML ${html.length} 字节）")
            return areaCache[key]?.second.orEmpty()
        }
        areaCache[key] = System.currentTimeMillis() to rooms
        YLog.i(id, "分区 $key -> ${rooms.size} 条（${rooms.take(2).joinToString("、") { it.anchor }}…）")
        return rooms
    }

    /** 命中的翻页参数变体下标（-1 = 还没命中，按 [partitionVariants] 顺序全试一遍） */
    private var partitionHit = -1

    /** 分区第 1 页起：借页面现签打分区房间接口，见 [areaRooms] 的注释 */
    private suspend fun pagedRooms(key: String, page: Int, size: Int): List<LiveRoom> {
        val variants = partitionVariants(key)
        val tries = if (partitionHit in variants.indices) listOf(partitionHit) else variants.indices.toList()
        for (i in tries) {
            val json = DyXhr.fetch(
                // 只用宿主页面装 sdk-glue；接口本身与它同源（live.douyin.com），不必另开分区页
                pageUrl = SEARCH_PAGE,
                reqUrl = partitionApi(key, page, size.coerceIn(1, 30), variants[i]),
                host = "live.douyin.com",
                mode = DyXhr.Mode.PARTITION,
            )
            val rooms = if (json == null) emptyList() else parseApiRooms(json)
            if (rooms.isEmpty()) {
                YLog.i(id, "分区翻页 $key p$page 变体 $i 没房间")
                continue
            }
            if (partitionHit != i) {
                partitionHit = i
                YLog.i(id, "分区翻页 $key 命中参数变体 $i，之后都用它")
            }
            YLog.i(id, "分区翻页 $key p$page -> ${rooms.size} 条（变体 $i）")
            return rooms
        }
        YLog.w(id, "分区翻页 $key p$page：${tries.size} 个参数变体都没回房间（这组参数没真机实测过）")
        return emptyList()
    }

    /**
     * 分区翻页接口的参数变体。`partition` 有 `4_103` 与 `103` 两种写法、`partition_type` 有带与不带，
     * 老版本还用过 `partition_id` / `type`，按「最常见 → 最老」的顺序排，命中后由 [partitionHit] 记住。
     */
    internal fun partitionVariants(key: String): List<List<Pair<String, String>>> {
        val num = key.removePrefix("4_")
        return listOf(
            listOf("partition" to key, "partition_type" to "4"),
            listOf("partition" to key, "partition_type" to "4", "sub_partition" to "0"),
            listOf("partition" to num, "partition_type" to "4"),
            listOf("partition" to num, "partition_type" to "4", "sub_partition" to "0"),
            listOf("partition_id" to num, "partition_type" to "4"),
            listOf("partition" to key, "type" to "4"),
        )
    }

    /** 分区房间接口的 URL：指纹 + 变体参数 + `offset/count`。单测点：断言三块都在 */
    internal fun partitionApi(
        key: String,
        page: Int,
        size: Int,
        variant: List<Pair<String, String>>,
    ): String {
        val q = buildList {
            addAll(FINGERPRINT)
            addAll(variant)
            add("count" to size.toString())
            add("offset" to (page * size).toString())
        }
        return "https://live.douyin.com/webcast/web/partition/detail/room/?" +
            q.joinToString("&") { "${it.first}=${enc(it.second)}" }
    }

    /** 分区翻页接口的精简回包 → [LiveRoom]。接口只列在播房，但状态仍按「源没给」留空 */
    internal fun parseApiRooms(json: String): List<LiveRoom> = runCatching {
        AppJson.parseToJsonElement(json).jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            val rid = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (rid.isBlank()) return@mapNotNull null
            LiveRoom(
                id = rid,
                uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
                title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                anchor = o["anchor"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                avatar = o["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
                area = "",
                sourceId = id,
                liveStatus = "",
            )
        }
    }.getOrElse {
        YLog.w(id, "分区翻页回包解析失败：${json.take(80)}")
        emptyList()
    }

    /** 拉一页分区 HTML。空 = 失败（不比页面大小，正常 1.6 MB，壳页只有几十 KB，交给解析判空） */
    private suspend fun categoryPage(url: String): String = runCatching {
        Http.call(
            url,
            mapOf(
                "User-Agent" to PAGE_UA,
                "Referer" to "https://live.douyin.com/",
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "zh-CN,zh;q=0.9",
            ),
            raw = true,
        ) { it.body.string().orEmpty() }
    }.getOrElse { e ->
        YLog.w(id, "分区页请求失败 $url ${e.javaClass.simpleName} ${e.message}")
        ""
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
     * 已推回去过的房间：`web_rid -> 时间戳`。feed 是纯随机推荐（连打交集 0），不做游标，
     * 只做**时间窗去重**：同一间房 10 分钟内不再出现。中间层 `loadMore` 也按 `sourceId:id` 去重，
     * 这里是第二道。
     */
    private val seen = LinkedHashMap<String, Long>()

    /** 一次调用最多打几次 feed：全是被过滤过的（窗口内大批重复）时再要一批 */
    private val feedTries = 3

    // ---------------- 搜索 ----------------

    /**
     * 搜直播间。
     *
     * `/aweme/v1/web/live/search/` 由 `live.douyin.com/category/4_101` 页面自己的 XHR 发出时
     * 回 **200 + 648 KB 真实直播间**（`data[].lives`）；同一条 URL 页面外裸放只回 543 字节
     * `verify_check`。所以走 [DyXhr] 借页面现签，不做纯算 a_bogus。
     *
     * 抖音没有「翻页上文」，`offset = page * size` 直接给。
     */
    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        if (keyword.isBlank()) return emptyList()
        val json = DyXhr.fetch(
            pageUrl = SEARCH_PAGE,
            reqUrl = searchApi(keyword, page, size),
            host = "live.douyin.com",
        ) ?: return emptyList()
        val rooms = parseSearch(json)
        YLog.i(id, "搜索「$keyword」p$page -> ${rooms.size} 个直播间")
        return rooms
    }

    private fun searchApi(keyword: String, page: Int, size: Int): String {
        val enc = java.net.URLEncoder.encode(keyword, "UTF-8")
        return "https://live.douyin.com/aweme/v1/web/live/search/?device_platform=webapp&aid=6383" +
            "&channel=channel_pc_web&search_channel=aweme_live&keyword=$enc" +
            "&search_source=switch_tab&offset=${page * size}&count=$size" +
            "&pc_client_type=1&version_code=170400&version_name=17.4.0" +
            "&cookie_enabled=true&platform=PC&browser_language=zh-CN&browser_platform=Win32" +
            "&browser_name=Chrome&browser_version=138.0.0.0&browser_online=true"
    }

    /** [DyXhr] 回的是精简 JSON 数组（抽取在页面里做），这里只摊成 [LiveRoom] */
    private fun parseSearch(json: String): List<LiveRoom> = runCatching {
        AppJson.parseToJsonElement(json).jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            val rid = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (rid.isBlank()) return@mapNotNull null
            LiveRoom(
                id = rid,
                uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
                title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                anchor = o["anchor"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                avatar = o["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
                area = o["area"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sourceId = id,
                liveStatus = LiveRoom.STATUS_ON,
            )
        }
    }.getOrElse {
        YLog.w(id, "搜索结果解析失败：${json.take(80)}")
        emptyList()
    }

    /**
     * 直播弹幕。先 `enter` 一次拿内部 room id —— ws 只认 `id_str`，拿 `web_rid` 连上去是空房。
     * 进房失败（未登录/被风控回空字节）就没有弹幕：不硬造一条假的「暂无弹幕」。
     */
    override fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? = flow {
        val room = enterRoom(roomId)
        val internal = (room?.get("id_str") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (internal.isBlank()) {
            YLog.w(id, "弹幕 room=$roomId 拿不到内部 id（进房失败），本次不开弹幕")
            return@flow
        }
        emitAll(DouyinDanmaku.flow(roomId, internal))
    }

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {        val want = size.coerceIn(1, 40)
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
        // 空字节/超时都重试一次：进房偶发「200 空字节」多半是风控瞬时抖动，隔 600ms 再打一次能过。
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
            val room = parseEnterBody(body, roomId)
            if (room != null) return room
        }
        // 接口不通（2027-01-01 起带真登录 Cookie 也回空字节，见 [DouyinRoomPage]）→ 读房间页 SSR。
        // 页面免登录、不需要签名，房间对象与接口同构，下游的 state/play/弹幕解析一行都不用改。
        val room = roomPageRoom(roomId)
        if (room != null) return room
        YLog.w(id, "进房两次都空、房间页也没数据 room=$roomId（界面走网页兜底）")
        return null
    }

    /** 房间页 SSR → 房间对象。页面没拿到 / 没解析到都回 null，不抛 */
    private suspend fun roomPageRoom(roomId: String): JsonObject? {
        val html = runCatching {
            Http.call(
                webUrl(roomId),
                mapOf(
                    "User-Agent" to PAGE_UA,
                    "Referer" to "https://live.douyin.com/",
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "zh-CN,zh;q=0.9",
                ),
                raw = true,
            ) { it.body.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "房间页请求失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val room = DouyinRoomPage.roomOf(html)
        if (room == null) {
            YLog.w(id, "房间页没解析到 roomStore.roomInfo.room room=$roomId（HTML ${html.length} 字节）")
        } else {
            YLog.i(id, "房间数据改走页面 SSR room=$roomId（HTML ${html.length} 字节）")
        }
        return room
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
        startedAt = startedAtOf(room),
        online = onlineOf(room),
    )

    /**
     * 开播时间：`create_time` 是 unix 秒（个别回包给毫秒），换算成毫秒交给界面；
     * 拿不到或明显不是时间戳就回 0 —— 卡片宁可不画「已播时长」，也不拿错误时间凑一个。
     */
    internal fun startedAtOf(room: JsonObject): Long {
        val v = room["create_time"]?.jsonPrimitive?.longOrNull ?: return 0L
        return when {
            v > 1_000_000_000_000L -> v
            v > 1_000_000_000L -> v * 1000L
            else -> 0L
        }
    }

    /**
     * 批量问开播状态。
     *
     * 抖音没有「一次问多个房间」的 web 接口，只能逐个进房；所以**串行**问、一次最多
     * [MAX_STATES] 个 —— 并发打只会把进房打到风控，慢一点但问得到。
     * 代价要心里有数：进房接口现在回空字节，真正的数据来自房间页（gzip 后约 91 KB／间，
     * 登录态下 87 KB），40 间 ≈ 3.6 MB／轮；关注轮询是 2 分钟一轮。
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
        val hls = hlsMap(room)
        val flv = flvMap(room)
        val avail = QUALITY_ORDER.filter {
            hls[it.first]?.isNotBlank() == true || flv[it.first]?.isNotBlank() == true
        }
        if (avail.isEmpty()) {
            YLog.w(id, "取流无档位 room=$roomId（hls/flv 两条 map 都空）")
            return null
        }
        // 只有 UA + Referer，**不带 Cookie**：CDN 上那条 10 KB 登录 Cookie 会被回 400
        val playHeaders = mapOf("User-Agent" to UA, "Referer" to "https://live.douyin.com/$roomId")
        // 候选顺序：先按请求的档位，再按 QUALITY_ORDER 往下；同一档 HLS 在前、FLV 在后。
        // 抖音的 hls 地址偶发只给部分档位，flv 那条往往还在，多一条线就多一次救活的机会。
        val wantKey = pickQuality(hls, quality)?.key ?: pickQuality(flv, quality)?.key ?: return null
        val ordered = listOf(wantKey) + avail.map { it.first }.filter { it != wantKey }
        val candidates = ordered.flatMap { key ->
            listOfNotNull(
                hm(hls, key)?.let { Pick(key, labelOf(key), it, "hls") },
                hm(flv, key)?.let { Pick(key, labelOf(key), it, "flv") },
            )
        }
        var picked: Pick? = null
        for (c in candidates) {
            if (probe(c.url, playHeaders)) {
                picked = c
                break
            }
            YLog.w(id, "取流探测失败 room=$roomId 档位=${c.label}/${c.format}")
        }
        val win = picked ?: run {
            YLog.w(id, "取流失败 room=$roomId：${candidates.size} 条线路全不通")
            return null
        }
        YLog.i(id, "取流 room=$roomId -> ${win.label}/${win.format}（${avail.size} 档可选）")
        return LivePlay(
            url = win.url,
            format = win.format,
            quality = win.label,
            qualities = avail.map { LiveQuality(it.first, it.second) },
            line = "douyincdn",
            headers = playHeaders,
        )
    }

    /** map 里这一档的地址（`http://` 换 `https://`，免得 cleartext 被拦）；没有回 null */
    private fun hm(map: Map<String, String>, key: String): String? {
        val raw = map[key]?.takeIf { it.isNotBlank() } ?: return null
        return if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
    }

    private fun labelOf(key: String): String =
        QUALITY_ORDER.firstOrNull { it.first == key }?.second ?: key

    /** 选中的档位。`key` 是站点原值（进日志），`label` 是界面文案，`format` 是 hls / flv */
    internal data class Pick(
        val key: String,
        val label: String,
        val url: String,
        val format: String = "hls",
    )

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

    /** 探测一条地址：HLS 看正文是不是 `#EXTM3U`，FLV 看文件头 `FLV`。失败回 false，不抛 */
    private suspend fun probe(url: String, headers: Map<String, String>): Boolean = runCatching {
        Http.call(url, headers, raw = true) { resp ->
            val b = resp.body.bytes()
            val head = String(b.copyOf(minOf(b.size, 7)), Charsets.ISO_8859_1)
            head.startsWith("#EXTM3U") || head.startsWith("FLV")
        }
    }.getOrDefault(false)

    /** `stream_url.hls_pull_url_map` → (档位 key, url)。空 map / 缺字段都回空 */
    internal fun hlsMap(room: JsonObject): Map<String, String> = pullMap(room, "hls_pull_url_map")

    /** FLV 那条：HLS 某档挂了时它常常还在，格式上 media3 的 FlvExtractor 能直接吃 */
    internal fun flvMap(room: JsonObject): Map<String, String> = pullMap(room, "flv_pull_url")

    private fun pullMap(room: JsonObject, field: String): Map<String, String> {
        val su = room["stream_url"] as? JsonObject ?: return emptyMap()
        val map = su[field] as? JsonObject ?: return emptyMap()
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
