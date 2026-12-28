package com.yanchi.music.data.source.bilibili

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * B 站音频源。
 *
 * 搜索走 web-interface/search/type?videos，音频走 playurl 的 dash.audio（m4s，纯音频）。
 * CDN 校验 UA/Referer/Cookie，所以播放头必须与取流请求一致，靠 PlaybackHeaders 带下去。
 * 无歌词（B 站视频没有 LRC，字幕另说），返回 null。
 */
class BilibiliSource : HttpSource(), com.yanchi.music.data.source.VideoSource {
    override val id = "bilibili"
    override val displayName = "B站"
    override val spec = SourceSpec(
        id = "bilibili",
        displayName = "B站",
        group = SourceSpec.GROUP_PLATFORM,
        note = "搜索 412 要 Cookie（buvid3）+ Referer；搜歌走音乐区，MV 栏走全站",
        kinds = setOf(MediaKind.AUDIO, MediaKind.VIDEO),
        login = true,
    )

    /**
     * 音频 + 视频两类都提供。
     *
     * 它取的一直是 `dash.audio` 那条纯音频流（m4s），本来就是能当歌听的；
     * 只登记成 VIDEO 的后果是「搜歌时它根本不参与」——`enabledSongSources()` 只收 AUDIO。
     * MV 栏走的是另一个方法 `searchMvs()`，不受这里影响。
     */
    override val kinds: Set<MediaKind> = setOf(MediaKind.AUDIO, MediaKind.VIDEO)


    /**
     * 兜底指纹：只在 `Buvid.finger` 还没取到真值时用。
     *
     * 0.18.12 之前**所有**请求都用这个自拼的 `UUIDinfoc`——真机上这就是 412 的主因：
     * `api.bilibili.com` 对 web 接口认 spi 下发的真 `buvid3`，自拼值能过一部分（搜索偶尔成功），
     * 但取流、弹幕、空间接口踩中的概率明显高。现在真值优先，自拼只做兜底。
     */
    private val buvid: String = UUID.randomUUID().toString().replace("-", "").uppercase() + "infoc"

    private fun identityCookie(): String {
        val real = Buvid.current()
        val raw = if (real != null) "buvid3=${real.first}; buvid4=${real.second}" else "buvid3=$buvid"
        return AuthHeaders.cookie("https://www.bilibili.com", raw)
    }

    /** 先把真身份要下来（命中缓存就是一次内存读）；失败不抛，走兜底 */
    private suspend fun warmIdentity() {
        val got = runCatching {
            Buvid.finger(mapOf("User-Agent" to UA, "Referer" to "https://www.bilibili.com/"))
        }.getOrNull()
        if (got == null) com.yanchi.music.core.log.YLog.w(id, "真 buvid 没取到，本次请求用兜底指纹")
    }

    private fun searchHeaders() = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.bilibili.com/",
        "Cookie" to identityCookie(),
    )

    /** 播放头：CDN 认这一套，和 searchHeaders 保持一致 */
    private fun playHeaders() = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.bilibili.com/",
        "Origin" to "https://www.bilibili.com",
        "Cookie" to identityCookie(),
    )

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://api.bilibili.com/x/web-interface/search/type"
                .toHttpUrl().newBuilder()
                .addQueryParameter("search_type", "video")
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                // tids=3 是音乐区（130 音乐综合 / 193 MV / 31 翻唱 都在它下面）。
                // 不加的话搜「晴天」会混进日常 vlog、鬼畜这些——它在搜歌里是音乐源，不该出这些
                .addQueryParameter("tids", "3")
                .build()

            Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
                if (!resp.isSuccessful) throw Fails.http("bilibili", resp.code)
                val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@call emptyList()
                val items = root["data"]?.jsonObject?.get("result")?.jsonArray
                    ?: return@call emptyList()

                items.mapNotNull { el ->
                    val o = el.jsonObject
                    val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val durMs = parseDuration(o["duration"]?.jsonPrimitive?.contentOrNull) ?: 0L
                    if (durMs > 0 && durMs < 30_000L) return@mapNotNull null // 30 秒以下基本是片段
                    val cover = o["pic"]?.jsonPrimitive?.contentOrNull
                        ?.let { if (it.startsWith("//")) "https:$it" else it }

                    Song(
                        id = bvid,
                        sourceId = id,
                        title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                        artist = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        album = "",
                        coverUrl = cover,
                        durationMs = durMs,
                        extra = o["aid"]?.jsonPrimitive?.longOrNull?.toString() ?: "",
                    )
                }
                    .filter { it.title.isNotBlank() }
                    .distinctBy { it.id }
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            val cid = fetchCid(song.id) ?: return@io null
            val url = "https://api.bilibili.com/x/player/playurl".toHttpUrl().newBuilder()
                .addQueryParameter("bvid", song.id)
                .addQueryParameter("cid", cid.toString())
                .addQueryParameter("fnval", "16")
                .addQueryParameter("fourk", "1")
                .build()
            Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
                if (!resp.isSuccessful) return@call null
                val root = runCatching { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@call null
                val audios = root["data"]?.jsonObject?.get("dash")?.jsonObject
                    ?.get("audio")?.jsonArray
                    ?: return@call null
                val best = audios.map { it.jsonObject }
                    .maxByOrNull { it["bandwidth"]?.jsonPrimitive?.longOrNull ?: 0L }
                    ?: return@call null
                val streamUrl = best["baseUrl"]?.jsonPrimitive?.contentOrNull
                    ?: best["base_url"]?.jsonPrimitive?.contentOrNull
                    ?: return@call null
                val bandwidth = best["bandwidth"]?.jsonPrimitive?.longOrNull ?: 0L

                StreamInfo(
                    url = streamUrl,
                    quality = when {
                        bandwidth >= 150_000L -> Quality.EXHIGH
                        bandwidth >= 90_000L -> Quality.HIGH
                        else -> Quality.STANDARD
                    },
                    sizeBytes = 0L,
                    format = "m4a",
                    headers = playHeaders(),
                )
            }
        }

    /**
     * MV 搜索：同一个 search/type 接口，但保留 up 主、播放量、时长，用来做「MV」分类。
     *
     * 实测 2026-12-10：带 buvid3 才能过 412 风控；结果里 title 带 <em> 高亮标签、pic 是 // 开头。
     */
    suspend fun searchMvs(
        keyword: String,
        page: Int = 1,
        limit: Int = 12,
        /** 发现页的子分类自己就是关键词（"翻唱"/"演奏"），不需要再补 "MV" */
        appendMvSuffix: Boolean = true,
    ): List<MvItem> =
        io {
            warmIdentity()
            val url = "https://api.bilibili.com/x/web-interface/search/type"
                .toHttpUrl().newBuilder()
                .addQueryParameter("search_type", "video")
                .addQueryParameter("keyword", if (appendMvSuffix) "$keyword MV" else keyword)
                .addQueryParameter("page", page.toString())
                .addQueryParameter("page_size", limit.toString())
                .build()
            Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
                if (!resp.isSuccessful) throw Fails.http("bilibili", resp.code)
                val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@call emptyList()
                val items = root["data"]?.jsonObject?.get("result")?.jsonArray
                    ?: return@call emptyList()
                items.mapNotNull { el ->
                    val o = el.jsonObject
                    val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    if (title.isBlank()) return@mapNotNull null
                    MvItem(
                        id = bvid,
                        aid = o["aid"]?.jsonPrimitive?.longOrNull ?: 0L,
                        title = title,
                        author = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull
                            ?.let { if (it.startsWith("//")) "https:$it" else it },
                        durationMs = parseDuration(o["duration"]?.jsonPrimitive?.contentOrNull) ?: 0L,
                        playCount = o["play"]?.jsonPrimitive?.longOrNull ?: 0L,
                        likeCount = o["like"]?.jsonPrimitive?.longOrNull ?: 0L,
                        // 搜索结果的字段是平铺的：upic 就是 UP 头像，mid 是 UP 的号
                        authorFace = o["upic"]?.jsonPrimitive?.contentOrNull
                            ?.let { if (it.startsWith("//")) "https:$it" else it },
                        authorMid = o["mid"]?.jsonPrimitive?.longOrNull ?: 0L,
                        sourceId = id,
                    )
                }.distinctBy { it.id }.take(limit)
            }
        }

    /**
     * 中间层要的「视频搜索」：内部把 0 起页码换成 B 站 1 起的 `page`。
     *
     * `mvOnly` 决定补不补 "MV" 后缀：视频 tab 搜「这个词的视频」，MV tab 搜「这个词的 MV」。
     * 这个差别以前写在 `SearchController` 的两个分支里，中间层接管后由槽位决定。
     */
    override suspend fun videoSearch(keyword: String, page: Int, size: Int, mvOnly: Boolean): List<MvItem> =
        searchMvs(keyword, page + 1, size, appendMvSuffix = mvOnly)

    /**
     * 发现页「MV」分类的列表。
     *
     * 实测 2026-12-10（免登录仅 buvid3）：
     *  - page=0 走音乐区排行榜 `x/web-interface/ranking/v2?rid=3`，一次给 97 条，按播放量排，
     *    拿不到分页参数，所以首页就吃这一份；
     *  - page>=1 走分区最新 `x/web-interface/newlist?rid=3&ps=&pn=`（20/页，可一直翻，count 恒为 0 不可信，
     *    以「返回空」作为到底），用来续接懒加载。
     * 两条都要 `Cookie: buvid3=` + Referer，否则 412。
     */
    override suspend fun mvFeed(page: Int, size: Int): List<MvItem> = io {
        warmIdentity()
        val url = if (page <= 0) {
            "https://api.bilibili.com/x/web-interface/ranking/v2?rid=3&type=all"
        } else {
            "https://api.bilibili.com/x/web-interface/newlist?rid=3&ps=$size&pn=$page"
        }
        Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
            if (!resp.isSuccessful) throw Fails.http("bilibili", resp.code)
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
            if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@call emptyList()
            val data = root["data"]?.jsonObject ?: return@call emptyList()
            val arr = (data["list"] as? JsonArray) ?: (data["archives"] as? JsonArray) ?: return@call emptyList()
            arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
                val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!bvid.startsWith("BV")) return@mapNotNull null
                val seconds = o["duration"]?.jsonPrimitive?.intOrNull ?: 0
                MvItem(
                    id = bvid,
                    // 排行榜/热门给 aid，推荐流(rcmd)只有 id 这个数字字段，就是 aid
                    aid = o["aid"]?.jsonPrimitive?.longOrNull ?: o["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    cid = o["cid"]?.jsonPrimitive?.longOrNull ?: 0L,
                    title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                    author = (o["owner"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    authorFace = (o["owner"] as? JsonObject)?.get("face")?.jsonPrimitive?.contentOrNull,
                    authorMid = (o["owner"] as? JsonObject)?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
                    coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull,
                    durationMs = seconds.toLong() * 1000,
                    playCount = ((o["stat"] as? JsonObject)?.get("view")?.jsonPrimitive?.longOrNull) ?: 0L,
                    likeCount = ((o["stat"] as? JsonObject)?.get("like")?.jsonPrimitive?.longOrNull) ?: 0L,
                    sourceId = id,
                )
            }
        }
    }

    /**
     * 单条视频的元数据（调试直达 & 视频流的「按 bvid 定位」用）。
     *
     * `x/web-interface/view` 不带真 buvid 会回 HTML(412) —— 0.18.9 实测：只带自拼 `UUIDinfoc`
     * 直接被风控页拦掉，`x/frontend/finger/spi` 拿到的 `b_3`/`b_4` 才 code=0。
     * 所以这里必须走 [Buvid.finger]。拿不到就返回 null，由调用方如实报失败。
     */
    suspend fun mvMeta(bvid: String): MvItem? = io {
        if (!bvid.startsWith("BV")) return@io null
        val (b3, b4) = Buvid.finger(mapOf("User-Agent" to UA, "Referer" to "https://www.bilibili.com/"))
            ?: return@io null
        val headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://www.bilibili.com/",
            "Cookie" to AuthHeaders.cookie("https://www.bilibili.com", "buvid3=$b3; buvid4=$b4"),
        )
        Http.call("https://api.bilibili.com/x/web-interface/view?bvid=$bvid", headers, raw = true) { resp ->
            if (!resp.isSuccessful) return@call null
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
            if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@call null
            val d = root["data"]?.jsonObject ?: return@call null
            val owner = d["owner"] as? JsonObject
            MvItem(
                id = bvid,
                aid = d["aid"]?.jsonPrimitive?.longOrNull ?: 0L,
                cid = d["cid"]?.jsonPrimitive?.longOrNull ?: 0L,
                title = cleanTitle(d["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                author = owner?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                authorFace = owner?.get("face")?.jsonPrimitive?.contentOrNull,
                authorMid = owner?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
                coverUrl = d["pic"]?.jsonPrimitive?.contentOrNull,
                durationMs = (d["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000,
                playCount = ((d["stat"] as? JsonObject)?.get("view")?.jsonPrimitive?.longOrNull) ?: 0L,
                likeCount = ((d["stat"] as? JsonObject)?.get("like")?.jsonPrimitive?.longOrNull) ?: 0L,
                sourceId = id,
            )
        }
    }

    /**
     * 视频流（发现页「视频」栏，上下滑那种）用的综合热门。
     *
     * 实测用的 `x/web-interface/popular?ps=&pn=`，返回 data.list（bvid/title/owner/pic/duration/stat.view），
     * 和 mvFeed 的字段一致，所以共用一套解析。pn 从 1 开始，返回空即到底。
     */
    suspend fun videoFeed(page: Int, size: Int = 20): List<MvItem> = io {
        warmIdentity()
        val rnd = kotlin.random.Random(System.currentTimeMillis())
        val rec = runCatching { rcmdFeed(10, rnd) }.getOrDefault(emptyList())
        val hot = runCatching {
            popularFeed(if (page == 0) rnd.nextInt(1, 9) else rnd.nextInt(2, 9), size)
        }.getOrDefault(emptyList())
        val rank = if (page == 0) {
            runCatching { rankingFeed() }.getOrDefault(emptyList()).shuffled(rnd).take(12)
        } else emptyList()
        // 推荐打头：fresh_idx 每次都随机，所以首条不再老是热门第一页那一支
        val merged = if (page == 0) (rec + hot + rank) else (rec + hot)
        // rcmd 那条要 wbi 签名，失败时是**静默返回 0 条**（code=0、data.item 空），
        // 不报错也不提示 —— 只从日志能看出来它这一路空。写清楚，免得又像「没数据」。
        com.yanchi.music.core.log.YLog.i(id, "视频流 p=$page rcmd=${rec.size} popular=${hot.size} rank=${rank.size}")
        if (merged.isEmpty()) {
            // 三路全空（wbi 静默空 + popular 被 -352/-412 顶掉）时，用 ranking/v2 兜底：
            // 实测这条不带任何签名，全站 100 条、分区 93 条，是当前唯一稳定的无签名入口。
            val fb = runCatching { rankingFeed() }.getOrDefault(emptyList())
            com.yanchi.music.core.log.YLog.w(
                id,
                if (fb.isEmpty()) "视频流三路全空，ranking/v2 兜底也空（真没数据或全被限流）"
                else "视频流三路全空，改用 ranking/v2 兜底 ${fb.size} 条",
            )
            fb.distinctBy { it.id }
        } else {
            merged.distinctBy { it.id }
        }
    }

    /** 热门（推荐位）：pn 从 1 开始，实测能翻到 8 页以上 */
    private suspend fun popularFeed(pn: Int, size: Int): List<MvItem> = fetchList(
        "https://api.bilibili.com/x/web-interface/popular?ps=$size&pn=$pn"
    ) { d -> d["list"] as? JsonArray }

    /** 全站排行榜（热点），一次给 100 条，首屏随取 12 条掺进去 */
    private suspend fun rankingFeed(): List<MvItem> = fetchList(
        "https://api.bilibili.com/x/web-interface/ranking/v2?rid=0&type=all"
    ) { d -> d["list"] as? JsonArray }

    /** 推荐流，fresh_idx 每次随机，所以每次进来都是新的一批 */
    private suspend fun rcmdFeed(size: Int, rnd: kotlin.random.Random): List<MvItem> = fetchList(
        "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd?ps=$size&fresh_type=3" +
            "&fresh_idx=${rnd.nextInt(1, 6)}&fresh_idx_1h=${rnd.nextInt(1, 6)}"
    ) { d -> (d["item"] as? JsonArray) ?: (d["list"] as? JsonArray) }

    private suspend fun fetchList(url: String, pick: (JsonObject) -> JsonArray?): List<MvItem> =
        io {
            Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
                if (!resp.isSuccessful) return@call emptyList<MvItem>()
                val root = runCatching { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@call emptyList<MvItem>()
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@call emptyList<MvItem>()
                val data = root["data"]?.jsonObject ?: return@call emptyList<MvItem>()
                val arr = pick(data) ?: return@call emptyList<MvItem>()
                arr.mapNotNull { it as? JsonObject }.mapNotNull { toMvItem(it) }
            }
        }

    private fun toMvItem(o: JsonObject): MvItem? {
        val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return null
        // 特殊卡片（广告位/直播卡）bvid 是空串，放进去就是一条永远取不到流的死条目
        if (!bvid.startsWith("BV")) return null
        val seconds = o["duration"]?.jsonPrimitive?.intOrNull ?: 0
        return MvItem(
            id = bvid,
            aid = o["aid"]?.jsonPrimitive?.longOrNull ?: o["id"]?.jsonPrimitive?.longOrNull ?: 0L,
            cid = o["cid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
            author = (o["owner"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            authorFace = (o["owner"] as? JsonObject)?.get("face")?.jsonPrimitive?.contentOrNull,
            authorMid = (o["owner"] as? JsonObject)?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
            coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull,
            durationMs = seconds.toLong() * 1000,
            playCount = ((o["stat"] as? JsonObject)?.get("view")?.jsonPrimitive?.longOrNull) ?: 0L,
            likeCount = ((o["stat"] as? JsonObject)?.get("like")?.jsonPrimitive?.longOrNull) ?: 0L,
            sourceId = id,
        )
    }

    /** dash 里一条流的所有候选地址：baseUrl 先，backupUrl 备用 */
    private fun candidatesOf(o: JsonObject?): List<String> {
        o ?: return emptyList()
        val out = mutableListOf<String>()
        (o["baseUrl"] ?: o["base_url"])?.jsonPrimitive?.contentOrNull?.let { out += it }
        ((o["backupUrl"] ?: o["backup_url"]) as? JsonArray)?.forEach { e ->
            e.jsonPrimitive.contentOrNull?.let { u -> if (u !in out) out += u }
        }
        return out
    }

    /**
     * MV 播放地址：pagelist 拿 cid → playurl 用 fnval=16（dash）。
     *
     * 实测（2026-12-10）：
     *  - `fnval=1`/`0` 返回 durl，音视频合一，但**最高只到 360p**（quality=16），
     *    这就是「B 站登录了还是 360p」的真因 —— 拿的是只给 360p 的那条接口。
     *  - `fnval=16` 返回 dash：video 是 [{id:80,64,32,16}]、audio 是 [{id:30280,30232,30216}]，
     *    分成两路，必须自己合流。免登录只放 16/32（360p/480p）；带 SESSDATA 才出现 64/80。
     * 所以画质取决于两件事：本地有没有 SESSDATA，以及播放器会不会合流（这里交给播放页做）。
     */
    suspend fun mvStream(bvid: String, cidOverride: Long? = null): MvStream? = io {
        warmIdentity()
        fun fail(why: String): MvStream? {
            mvErrors[bvid] = why
            com.yanchi.music.core.log.YLog.w(id, "MV 取不到直链 $bvid -> $why")
            return null
        }
        val cid = cidOverride ?: fetchCid(bvid) ?: return@io fail("取不到 cid（视频可能已删/私有）")
        val url = "https://api.bilibili.com/x/player/playurl".toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid)
            .addQueryParameter("cid", cid.toString())
            .addQueryParameter("fnval", "16")
            .addQueryParameter("fourk", "1")
            .build()
        // 局部函数原来是普通 fun；改成 suspend 才能在 lambda 里用 Http.call。
        // 调用点在 io {} 里，本来就是 suspend 上下文，行为不变。
        suspend fun fetchOnce(): kotlinx.serialization.json.JsonObject? = runCatching {
            Http.call(url.toString(), searchHeaders(), raw = true) { resp ->
                if (!resp.isSuccessful) return@call null
                runCatching { AppJson.parseToJsonElement(resp.body.string()).jsonObject }.getOrNull()
            }
        }.getOrNull()

        var root = fetchOnce()
        // -352 / -412 / -799 是 B 站的频控/风控，多数是瞬时的：隔 700ms 再打一次通常就过。
        // 以前这里直接 return null，用户看到的就是「经常取不到直链 + 风控提示」。
        if (root != null) {
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            if (code == -352 || code == -412 || code == -799 || code == -509) {
                com.yanchi.music.core.log.YLog.w(id, "MV playurl 风控 code=$code ${root["message"]}，700ms 后重试")
                kotlinx.coroutines.delay(700)
                root = fetchOnce()
            }
        }
        if (root == null) return@io fail("playurl 返回不是 JSON（多半是登录墙/验证页）")
        run {
            if (root["code"]?.jsonPrimitive?.intOrNull != 0) {
                val code = root["code"]?.jsonPrimitive?.intOrNull
                val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val why = when (code) {
                    -352, -412, -799 -> "风控（$code），稍后再试或换个画质"
                    -404 -> "没有版权/已下架"
                    -403 -> "地区限制"
                    -10403 -> "大会员专享"
                    else -> "接口返回 $code"
                }
                return@io fail("$why / $msg")
            }
            val data = root["data"]?.jsonObject ?: return@io null

            // 有 dash 就走合流；老视频只给 durl 时退回单文件（那档天然只有 360p）
            val dash = data["dash"]?.jsonObject
            if (dash != null) {
                val videos = dash["video"]?.jsonArray?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                    .orEmpty()
                val audios = dash["audio"]?.jsonArray?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                    .orEmpty()
                // 同一档画质会同时给 avc1(H.264) 和 hev1(H.265) 两条，直接按 id 取会拿到 HEVC，
                // 部分机型解不了就是黑屏。所以：先只留 avc1，再按 id 取最高档。
                fun pickVideo(): kotlinx.serialization.json.JsonObject? {
                    val avc = videos.filter {
                        (it["codecs"]?.jsonPrimitive?.contentOrNull ?: "").startsWith("avc1")
                    }
                    return (avc.ifEmpty { videos })
                        .maxByOrNull { it["id"]?.jsonPrimitive?.intOrNull ?: 0 }
                }
                fun pickAudio(): kotlinx.serialization.json.JsonObject? =
                    audios.maxByOrNull { it["id"]?.jsonPrimitive?.intOrNull ?: 0 }
                val bestVideo = pickVideo()
                val bestAudio = pickAudio()
                // 节点先并按一下：B 站 backupUrl 里混着 edge.mountaintoys.cn:4483 这种死节点，
                // 以前"先拿第一个直接播"撞上它就只能黑屏干等（线上日志里 9 秒才切）。
                // 这里并发发 `Range: bytes=0-1`，谁先回 200/206 用谁，1.2 秒内全不通就退回第一路。
                val videoCands = candidatesOf(bestVideo)
                val audioCands = candidatesOf(bestAudio)
                val live = com.yanchi.music.core.network.NodeProbe.firstLive(videoCands, playHeaders())
                val ordered = if (live != null) listOf(live) + videoCands.filter { it != live } else videoCands
                val videoUrl = ordered.firstOrNull()
                val audioPick = audioCands.firstOrNull()
                val videoBackups = ordered.drop(1)
                val audioBackups = audioCands.drop(1)
                if (videoUrl != null) {
                    fun qnLabel(qn: Int): String = when (qn) {
                        127, 126, 125 -> "8K"
                        120 -> "4K"
                        116 -> "1080P60"
                        112 -> "1080P+"
                        80 -> "1080P"
                        74 -> "720P60"
                        64 -> "720P"
                        32 -> "480P"
                        16 -> "360P"
                        else -> "${qn}P"
                    }
                    val qid = bestVideo?.get("id")?.jsonPrimitive?.intOrNull ?: 0
                    val label = qnLabel(qid)
                    // 同一份 dash 里其实把这些档位都给了，按 codec 分类后每档取一条，
                    // 播放页的画质切换就读这里，不用再发一次 playurl
                    val avcList = videos.filter {
                        (it["codecs"]?.jsonPrimitive?.contentOrNull ?: "").startsWith("avc1")
                    }.ifEmpty { videos }
                    val variantList = avcList
                        .groupBy { it["id"]?.jsonPrimitive?.intOrNull ?: 0 }
                        .toSortedMap(compareByDescending { it })
                        .mapNotNull { (qnId, group) ->
                            val v = group.first()
                            val u = v["baseUrl"]?.jsonPrimitive?.contentOrNull
                                ?: v["base_url"]?.jsonPrimitive?.contentOrNull
                                ?: return@mapNotNull null
                            com.yanchi.music.data.model.MvVariant(
                                label = qnLabel(qnId),
                                videoUrl = u,
                                audioUrl = audioPick,
                            )
                        }
                    com.yanchi.music.core.log.YLog.i(
                        id,
                        "MV dash $bvid -> video=${videos.size} 路最高 $label，audio=${audios.size} 路",
                    )
                    mvErrors.remove(bvid)
                    return@io MvStream(
                        videoUrl = videoUrl,
                        audioUrl = audioPick,
                        label = label,
                        headers = playHeaders(),
                        variants = variantList,
                        videoBackups = videoBackups,
                        audioBackups = audioBackups,
                        pickedByProbe = live != null,
                    )
                }
            }

            // 退回 durl（音视频合一的老格式）
            val durl = data["durl"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("url")?.jsonPrimitive?.contentOrNull
                ?: return@io fail("dash 和 durl 都没给播放地址（真空源/该档画质不可用）")
            val q = data["quality"]?.jsonPrimitive?.intOrNull ?: 16
            com.yanchi.music.core.log.YLog.i(id, "MV durl $bvid -> quality=$q")
            mvErrors.remove(bvid)
            MvStream(
                videoUrl = durl,
                audioUrl = null,
                label = if (q == 16) "360P" else "${q}P",
                headers = playHeaders(),
            )
        }
    }

    /** 分 P 列表：一次 bvid 只发一次 pagelist，播放页的分 P 面板读这里 */
    override suspend fun parts(bvid: String): List<com.yanchi.music.data.source.VideoPart> = io {
        val arr = fetchPagesArray(bvid) ?: return@io emptyList()
        arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val cid = o["cid"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            com.yanchi.music.data.source.VideoPart(
                page = o["page"]?.jsonPrimitive?.intOrNull ?: 1,
                cid = cid,
                part = o["part"]?.jsonPrimitive?.contentOrNull ?: "",
                durationMs = (o["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
            )
        }.sortedBy { it.page }
    }

    // ===== VideoSource 契约：控制器只认这几个方法，不再认识 BilibiliSource =====
    //
    // B 站这边六个能力齐全（分P / 取流 / 弹幕 / 视频流 / 评论 / 子回复），
    // 下面几个是给中立签名做适配：方法体调的是本类原有的实现，不改行为。

    override suspend fun stream(
        videoId: String,
        cid: Long?,
        resign: Boolean,
    ): com.yanchi.music.data.model.MvStream? = mvStream(videoId, cid)

    override suspend fun danmaku(
        videoId: String,
        cid: Long,
        durationMs: Long,
    ): List<com.yanchi.music.data.model.DanmakuCue> = danmaku(cid, durationMs)

    override suspend fun feed(page: Int, size: Int, fresh: Boolean): List<com.yanchi.music.data.model.MvItem> =
        videoFeed(page, size)

    override val commentFailText: String = "这条没拿到 aid，评论读不到"

    override suspend fun comments(
        videoId: String,
        aid: Long,
        cursor: Long,
        size: Int,
    ): com.yanchi.music.data.model.CommentPage? {
        // 首屏没有游标 -> 走页码版第 1 页；有游标 -> 按游标续。
        // 以前这段判断在 `VideoController` 里，控制器得同时知道「页码版」和「游标版」两个方法名。
        if (aid <= 0L) return null
        return runCatching {
            if (cursor > 0L) commentsCursor(aid, cursor, size) else commentsPage(aid, 1, size)
        }.getOrNull()
    }

    override suspend fun replies(
        videoId: String,
        aid: Long,
        rootId: String,
        cursor: Long,
        size: Int,
    ): com.yanchi.music.data.model.CommentPage? =
        runCatching { subReplies(aid, rootId, 1, size) }.getOrNull()

    override suspend fun byBvid(bvid: String): com.yanchi.music.data.model.MvItem? =
        runCatching { mvMeta(bvid) }.getOrNull()

    // ================= 评论写操作 =================
    // 门槛是登录态：写接口必须带 SESSDATA，并且 csrf 参数要等于 Cookie 里的 bili_jct。
    // 两个接口的路径和参数形状已实测过（无登录态回 code=-101「账号未登录」，
    // 给个不存在的路径回 404 —— 不是猜的）。没登录态时如实回 NeedLogin，让界面去引导登录。

    override val canWriteComments: Boolean = true

    /**
     * 发评论能带图。
     *
     * 上传接口 `x/upload/web/image` 是实测出来的：不带登录态回 200/-101（接口存在，门槛是登录态），
     * 另外试的四个候选路径（`x/v2/reply/upload`、`x/reply/image/upload`、`x/comment/image/upload`、
     * `x/dynamic/feed/dyn_img/upload`）全 404。所以这里不是猜路径。
     */
    override val canPostImages: Boolean = true


    /** 写请求的头：必须带完整登录 Cookie（读评论那条刻意不带，写这条必须带） */
    private fun writeHeaders() = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.bilibili.com/",
        "Origin" to "https://www.bilibili.com",
        "Cookie" to identityCookie(),
    )

    /** csrf 就是 Cookie 里的 bili_jct，B 站每个写接口都拿它做 CSRF 校验 */
    private fun csrf(): String? =
        com.yanchi.music.core.auth.AuthHeaders.value("https://www.bilibili.com", "bili_jct")
            ?.takeIf { it.isNotBlank() }

    /** 写接口的 code → 三种结果（-101 未登录 / -111 csrf 不对 / 其它算失败） */
    private fun writeFail(code: Int, message: String): com.yanchi.music.data.model.CommentWrite = when (code) {
        -101 -> com.yanchi.music.data.model.CommentWrite.NeedLogin("没登录 B 站，去内容源里登录后再发")
        -111 -> com.yanchi.music.data.model.CommentWrite.NeedLogin("登录态过期了（csrf 不对），重新登录一次 B 站")
        else -> com.yanchi.music.data.model.CommentWrite.Fail("$message（code=$code）")
    }

    override suspend fun likeComment(
        videoId: String,
        aid: Long,
        rpid: String,
        like: Boolean,
    ): com.yanchi.music.data.model.CommentWrite = io {
        val csrf = csrf() ?: return@io com.yanchi.music.data.model.CommentWrite.NeedLogin(
            "没登录 B 站，去内容源里登录后再点赞"
        )
        if (aid <= 0L || rpid.isBlank()) {
            return@io com.yanchi.music.data.model.CommentWrite.Fail("这条评论缺 aid/rpid，没法点赞")
        }
        val body = listOf(
            "oid" to aid.toString(),
            "type" to "1",
            "rpid" to rpid,
            "action" to if (like) "1" else "0",
            "csrf" to csrf,
        ).joinToString("&") { (k, v) ->
            "$k=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        val root = runCatching {
            AppJson.parseToJsonElement(
                post("https://api.bilibili.com/x/v2/reply/action", body, writeHeaders(), raw = true)
            ).jsonObject
        }.getOrNull() ?: return@io com.yanchi.music.data.model.CommentWrite.Fail("点赞请求没回来")
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (code == 0) {
            com.yanchi.music.core.log.YLog.i(id, "评论 ${if (like) "点赞" else "取消赞"} rpid=$rpid ok")
            com.yanchi.music.data.model.CommentWrite.Ok()
        } else {
            com.yanchi.music.core.log.YLog.w(id, "点赞 rpid=$rpid code=$code $msg")
            writeFail(code, msg)
        }
    }

    override suspend fun postComment(
        videoId: String,
        aid: Long,
        message: String,
        rootId: String?,
        parentId: String?,
        images: List<com.yanchi.music.data.model.CommentImage>,
    ): com.yanchi.music.data.model.CommentWrite = io {
        val text = message.trim()
        if (text.isEmpty() && images.isEmpty()) {
            return@io com.yanchi.music.data.model.CommentWrite.Fail("内容是空的")
        }
        val csrf = csrf() ?: return@io com.yanchi.music.data.model.CommentWrite.NeedLogin(
            "没登录 B 站，去内容源里登录后再发"
        )
        if (aid <= 0L) return@io com.yanchi.music.data.model.CommentWrite.Fail("没拿到 aid，发不了")

        // 带图：先把每张图传到图床拿 url，任何一张失败就整条不发
        // （半截发出去、图丢一半，比一条都发不出去更糟）
        val pics = ArrayList<UploadedPic>(images.size)
        images.forEachIndexed { i, img ->
            when (val up = uploadCommentImage(csrf, img)) {
                is Uploaded.Upload -> pics += UploadedPic(up.url, up.width, up.height)
                is Uploaded.Bad -> {
                    com.yanchi.music.core.log.YLog.w(id, "评论第 ${i + 1} 张图没传上去：${up.message}")
                    return@io com.yanchi.music.data.model.CommentWrite.Fail(up.message)
                }
            }
        }

        val fields = ArrayList<Pair<String, String>>(10)
        fields += "oid" to aid.toString()
        fields += "type" to "1"
        fields += "message" to text
        fields += "plat" to "1"
        // 回复是两段式：root 是被回复的那条「楼」，parent 是被回复的那条具体评论。
        // 只回楼主时 parent 直接等于 root（B 站页面也是这么发的）。
        val root = rootId?.takeIf { it.isNotBlank() }
        if (root != null) {
            fields += "root" to root
            fields += "parent" to (parentId?.takeIf { it.isNotBlank() } ?: root)
        }
        // pictures 是「字符串化的 JSON 数组」，和普通表单字段一样被 URL 编码
        if (pics.isNotEmpty()) fields += "pictures" to picturesJson(pics)
        fields += "csrf" to csrf
        val body = fields.joinToString("&") { (k, v) ->
            "$k=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        val rootJson = runCatching {
            AppJson.parseToJsonElement(
                post("https://api.bilibili.com/x/v2/reply/add", body, writeHeaders(), raw = true)
            ).jsonObject
        }.getOrNull() ?: return@io com.yanchi.music.data.model.CommentWrite.Fail("发评论请求没回来")
        val code = rootJson["code"]?.jsonPrimitive?.intOrNull ?: -1
        val msg = rootJson["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (code != 0) {
            com.yanchi.music.core.log.YLog.w(id, "发评论 code=$code $msg（图 ${pics.size} 张）")
            return@io writeFail(code, msg)
        }
        val reply = rootJson["data"]?.jsonObject?.get("reply") as? JsonObject
        val made = reply?.let { commentOf(it) }
        com.yanchi.music.core.log.YLog.i(
            id, "发评论成功 ${made?.id ?: "（接口没回新评论）"} ${text.length} 字 图 ${pics.size} 张"
        )
        com.yanchi.music.data.model.CommentWrite.Ok(made)
    }

    // ================= 评论带图：上传 =================

    private class UploadedPic(val url: String, val width: Int, val height: Int)

    private sealed interface Uploaded {
        class Upload(val url: String, val width: Int, val height: Int) : Uploaded
        class Bad(val message: String) : Uploaded
    }

    /**
     * 传一张图到 B 站图床，拿回写进 `pictures` 的 url。
     *
     * 字段名用 web 端通用的 `file`；返回体的 url / 宽高按候选名取
     * （`url`|`img_url`、`image_width`|`width`），一个都取不到就如实报错并打原始 JSON
     * —— 结构对不上是站点的事，不是我猜一个值填进去。
     */
    private suspend fun uploadCommentImage(
        csrf: String,
        img: com.yanchi.music.data.model.CommentImage,
    ): Uploaded {
        val ext = when (img.mime.substringAfter('/', "jpeg")) {
            "png" -> "png"
            "webp" -> "webp"
            "gif" -> "gif"
            else -> "jpg"
        }
        val part = okhttp3.MultipartBody.Builder()
            .setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart(
                "file", "yt-comment.$ext",
                img.bytes.toRequestBody(img.mime.toMediaTypeOrNull()),
            )
            .addFormDataPart("csrf", csrf)
            .build()
        val resp = runCatching {
            fetch("https://api.bilibili.com/x/upload/web/image", writeHeaders(), body = part)
        }.getOrElse {
            return Uploaded.Bad("图片上传失败：${it.message ?: it::class.java.simpleName}")
        }
        val raw = resp.body
        val root = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return Uploaded.Bad("图片上传没回 JSON：${raw.take(120)}")
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            com.yanchi.music.core.log.YLog.w(id, "图片上传 code=$code $msg")
            return Uploaded.Bad(
                when (code) {
                    -101 -> "登录态过期了，重新登录 B 站再发"
                    -400, -412 -> "图片被站方拒了（code=$code $msg），换一张试试"
                    else -> "图片上传失败（code=$code $msg）"
                }
            )
        }
        val data = root["data"]?.jsonObject
        val url = (data?.get("url") ?: data?.get("img_url"))?.jsonPrimitive?.contentOrNull
            ?.let { if (it.startsWith("//")) "https:$it" else it }
            ?.takeIf { it.isNotBlank() }
        if (url == null) {
            com.yanchi.music.core.log.YLog.w(id, "图片上传返回不认识：${raw.take(400)}")
            return Uploaded.Bad("图片传上去了但返回里没有 url（结构变了，见运行日志）")
        }
        val w = (data?.get("image_width") ?: data?.get("width"))?.jsonPrimitive?.intOrNull ?: img.width
        val h = (data?.get("image_height") ?: data?.get("height"))?.jsonPrimitive?.intOrNull ?: img.height
        com.yanchi.music.core.log.YLog.i(id, "图片上传 ok ${w}x${h} ${img.size} 字节 -> ${url.take(80)}")
        return Uploaded.Upload(url, w, h)
    }

    /** `pictures` 要的是字符串化的 JSON 数组，字段名对齐 B 站 web 端 */
    private fun picturesJson(pics: List<UploadedPic>): String =
        JsonArray(
            pics.map { p ->
                kotlinx.serialization.json.buildJsonObject {
                    put("img_src", kotlinx.serialization.json.JsonPrimitive(p.url))
                    put("img_width", kotlinx.serialization.json.JsonPrimitive(p.width))
                    put("img_height", kotlinx.serialization.json.JsonPrimitive(p.height))
                }
            }
        ).toString()

    /**
     * 解析一条评论对象。和列表那两处同一套字段，单独抽出来是给「发评论接口把新评论原样回给我」用
     * —— 这样发完插进列表的是服务端真给的那条，不是本地拼的假条目。
     */
    private fun commentOf(o: JsonObject): com.yanchi.music.data.model.VideoComment? {
        val member = o["member"] as? JsonObject
        val rpid = o["rpid_str"]?.jsonPrimitive?.contentOrNull
            ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString() ?: return null)
        return com.yanchi.music.data.model.VideoComment(
            id = rpid,
            user = member?.get("uname")?.jsonPrimitive?.contentOrNull.orEmpty(),
            userMid = member?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
            avatar = member?.get("avatar")?.jsonPrimitive?.contentOrNull
                ?.let { if (it.startsWith("//")) "https:$it" else it },
            text = (o["content"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty(),
            likes = o["like"]?.jsonPrimitive?.intOrNull ?: 0,
            timeSec = o["ctime"]?.jsonPrimitive?.longOrNull ?: 0L,
            replyCount = o["rcount"]?.jsonPrimitive?.intOrNull ?: 0,
            rootId = rpid,
            emotes = emotesOf(o),
        )
    }

    private fun fetchPagesArray(bvid: String): JsonArray? {
        val url = "https://api.bilibili.com/x/player/pagelist".toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid)
            .build()
        return Http.newCall(url.toString(), searchHeaders(), raw = true).execute().use { resp ->
            if (!resp.isSuccessful) {
                com.yanchi.music.core.log.YLog.w(id, "pagelist $bvid HTTP ${resp.code}")
                return@use null
            }
            val root = runCatching { AppJson.parseToJsonElement(resp.body.string()).jsonObject }
                .getOrNull() ?: return@use null
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) {
                // 视频被删 / 私有 / 番剧或课程不开放：这里以前直接把 data 当数组读，
                // data 为 null 时会抛 "Element class X is not a JsonArray"，
                // 日志里就变成一句没头没尾的「MV 解析失败」，看不出真实原因
                com.yanchi.music.core.log.YLog.w(
                    id,
                    "pagelist $bvid code=$code ${root["message"]?.jsonPrimitive?.contentOrNull}",
                )
                return@use null
            }
            root["data"] as? JsonArray
        }
    }

    private fun fetchCid(bvid: String): Long? =
        fetchPagesArray(bvid)?.firstOrNull()?.jsonObject?.get("cid")?.jsonPrimitive?.longOrNull

    override suspend fun lyric(song: Song): String? = null

    /** 标题里带高亮标签和 HTML 实体，去掉才像歌名 */
    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()

    /** "4:30" / "25:11" / "1:02:03" → 毫秒 */
    private fun parseDuration(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val parts = value.split(":")
        if (parts.size !in 2..3) return null
        val nums = parts.mapNotNull { it.trim().toLongOrNull() }
        if (nums.size != parts.size) return null
        val sec = if (nums.size == 3) nums[0] * 3600 + nums[1] * 60 + nums[2]
        else nums[0] * 60 + nums[1]
        return sec * 1000
    }

    companion object {
        init {
            // B 站被风控就丢掉 buvid 的有效期，下一次 spi 重新要（spi 是身份请求，不带冷却）
            com.yanchi.music.core.network.RiskSignal.add { host, code ->
                if (host == "api.bilibili.com" && (code == 403 || code == 412 || code == 418 || code == 429)) {
                    Buvid.onRisk()
                }
            }
        }

        /** 最近一次取直链失败的原因（按 bvid），取到了就清掉；UI 用它区分「风控」和「真空源」 */
        private val mvErrors = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun mvStreamErrorOf(bvid: String): String? = mvErrors[bvid]

        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

        /**
         * 发现页 MV 的子分类。
         *
         * 实测 2026-12-10：B 站的子分区（原创音乐 28 / 翻唱 31 / 演奏 59 …）在新接口里已经废了 ——
         * `ranking/v2?rid=28` 全回 -400，`newlist?rid=28` archives 为空，`ranking/region?rid=28` 只有 4 个空 section。
         * 稳定出数据的只有主分区 rid=3（音乐区排行榜 97 条）。
         * 所以除「推荐」外，子分类都走站内搜索（search/type，词就是分类名），这条实测可用且能翻页。
         */
        val MV_CATS = listOf("推荐", "MV", "翻唱", "演奏", "说唱", "电音", "舞蹈", "现场")
        const val MV_RECOMMEND = "推荐"
    }
    // ===== UP 主主页（真接口，不走 WebView） =====

    /**
     * UP 主页一次取全：账号信息 + 首屏投稿，各自带失败原因。
     *
     * 为什么不让 UI 分别调 [spaceUser] / [spaceVideos]：两者都只回 null / emptyList，
     * 「接口失败」和「确实 0 条」分不开；而且 info 成功后投稿一 412，同一次进页面就成了
     * 「有头像没作品」，再点一次重试又整页空（族冷却里 info 一起被挡）。2026-12-27 真机日志：
     * 12:50:40 投稿 412、12:51:25 再 412 → 12:51:27 两条都「冷却中，还剩 18s」→ 页面空态，
     * 用户只能一直手点「重试」，而每次重试都落在冷却里。
     */
    data class SpaceBoard(
        /** null = 这次没读到（不是「没有这个用户」） */
        val user: com.yanchi.music.data.model.SpaceUser?,
        /** null = 这次没读到；空列表 = 读到了、确实没作品 */
        val videos: List<MvItem>?,
        val infoError: String?,
        val videosError: String?,
        /** 收尾时 `x/space/wbi` 这一族还剩多少毫秒冷却（0 = 没在冷却） */
        val coolLeftMs: Long,
        /** 投稿总数（`data.page.count`）；null = 这次没读到，算不出还有没有下一页 */
        val total: Long? = null,
    )

    /** 一页投稿：items=null 表示没读到；total=null 表示这次没拿到总数 */
    data class SpacePage(val items: List<MvItem>?, val total: Long?, val error: String?)

    suspend fun spaceBoard(mid: Long, page: Int = 0, size: Int = 20): SpaceBoard = io {
        if (mid <= 0L) return@io SpaceBoard(null, null, "mid 无效", null, 0L)
        val h = spaceHeaders()
        if (h == null) {
            com.yanchi.music.core.log.YLog.w(id, "空间接口拿不到 buvid，mid=$mid")
            return@io SpaceBoard(null, null, "取不到 buvid3/4（身份请求失败）", null, spaceCoolLeft())
        }
        val (u, ie) = spaceInfoOnce(h, mid)
        val pg = spaceVideosOnce(h, mid, page, size)
        SpaceBoard(u, pg.items, ie, pg.error, spaceCoolLeft(), pg.total)
    }

    private fun spaceCoolLeft(): Long = com.yanchi.music.core.network.HostGate
        .remainMs("https://api.bilibili.com/x/space/wbi/acc/info")

    /** 给中间层用：`x/space/wbi` 这一族当前还剩多少毫秒冷却 */
    fun coolLeftMsNow(): Long = spaceCoolLeft()

    /** 把异常翻成一句人话：冷却剩余 / HTTP 码 / 网络，给界面直接显示 */
    private fun spaceErrText(e: Throwable): String {
        val m = e.message.orEmpty()
        return when {
            "风控冷却中" in m -> "风控冷却中，${m.substringAfter("风控冷却中，").trim()}"
            "HTTP 412" in m -> "HTTP 412 被风控"
            "HTTP 403" in m -> "HTTP 403 被拒绝"
            "HTTP 352" in m -> "HTTP 352 风控校验失败"
            m.isNotBlank() -> "${e.javaClass.simpleName} ${m.take(60)}"
            else -> e.javaClass.simpleName
        }
    }

    /** 内部：取账号信息，同时把失败原因带出来（reason = null 表示成功） */
    private suspend fun spaceInfoOnce(
        h: Map<String, String>,
        mid: Long,
    ): Pair<com.yanchi.music.data.model.SpaceUser?, String?> {
        val key = runCatching { Wbi.key(h) }.getOrElse { e ->
            com.yanchi.music.core.log.YLog.w(id, "空间信息 wbi 失败 mid=$mid ${e.javaClass.simpleName} ${e.message}")
            return null to "wbi 签名没取到（${spaceErrText(e)}）"
        }
        val params = spaceFingerprint("mid", mid.toString())
        val q = Wbi.sign(params, key)
        val root = runCatching {
            jsonText(Wbi.url("/x/space/wbi/acc/info", q), h, raw = true).jsonObject
        }.getOrElse { e ->
            com.yanchi.music.core.log.YLog.w(id, "空间信息异常 mid=$mid ${e.javaClass.simpleName} ${e.message}")
            return null to spaceErrText(e)
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            com.yanchi.music.core.log.YLog.w(id, "空间信息 mid=$mid code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return null to "code=$code ${root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()}".trim()
        }
        val d = root["data"]?.jsonObject ?: return null to "接口回了 code=0 但没有 data"
        // `acc/info` 的 data 里**没有** stat（实测 keys：mid/name/sex/face/sign/rank/level/…），
        // 粉丝数要单独问 `x/relation/stat?mid=`；问不到就记 0，界面上少一行，不编数
        val stat = runCatching {
            jsonText("https://api.bilibili.com/x/relation/stat?vmid=$mid", h, raw = true).jsonObject
        }.getOrNull()?.takeIf { it["code"]?.jsonPrimitive?.intOrNull == 0 }?.get("data")?.jsonObject
        return com.yanchi.music.data.model.SpaceUser(
            mid = mid,
            name = d["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            face = d["face"]?.jsonPrimitive?.contentOrNull?.let { if (it.startsWith("//")) "https:$it" else it },
            sign = d["sign"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            follower = stat?.get("follower")?.jsonPrimitive?.longOrNull ?: 0L,
            following = stat?.get("following")?.jsonPrimitive?.longOrNull ?: 0L,
        ) to null
    }

    /**
     * UP 主投稿：`x/space/wbi/arc/search?mid=&pn=&ps=&order=pubdate`。
     *
     * 返回结构与搜索不同（`data.list.vlist`），封面字段叫 `pic`、时长叫 `length`（"12:34" 字符串）。
     * 分页从 1 开始，和站内其他接口的「从 0 开始」不一样 —— 这里显式 +1。
     */
    /** 投稿一页：`first` 是这页（null = 没读到），`second` 是失败原因（null = 成功） */
    suspend fun spaceVideosOr(mid: Long, page: Int = 0, size: Int = 20): SpacePage = io {
        if (mid <= 0L) return@io SpacePage(null, null, "mid 无效")
        val h = spaceHeaders() ?: return@io SpacePage(null, null, "取不到 buvid3/4（身份请求失败）")
        spaceVideosOnce(h, mid, page, size)
    }

    /** 内部：取投稿，同时把失败原因带出来（reason = null 表示成功，list 可能是空列表＝确实没作品） */
    private suspend fun spaceVideosOnce(
        h: Map<String, String>,
        mid: Long,
        page: Int,
        size: Int,
    ): SpacePage {
        val key = runCatching { Wbi.key(h) }.getOrElse { e ->
            com.yanchi.music.core.log.YLog.w(id, "空间投稿 wbi 失败 mid=$mid ${e.javaClass.simpleName} ${e.message}")
            return SpacePage(null, null, "wbi 签名没取到（${spaceErrText(e)}）")
        }
        val params = spaceFingerprint("mid", mid.toString()).toMutableMap()
        params["ps"] = size.toString()
        params["pn"] = (page + 1).toString()
        params["order"] = "pubdate"
        // 这四个参数一个都不能省（2026-12-27 用真实请求逐组验过）：
        // 只带 mid/ps/pn/order + dm_img_* 指纹 → HTTP **412 request was banned**；
        // 补上 tid=0 / keyword=（空串）/ special_type=0 / order_avoided=true → 200 且 vlist 有数据。
        // 少了它们不是「风控」，是服务端把请求判成非法；而被判 412 又会触发 `x/space/wbi` 族冷却，
        // 把同一秒里的 acc/info 一起拖死 —— 真机上就是「第二次进主页必空、投稿永远 0」。
        params["tid"] = "0"
        params["keyword"] = ""
        params["special_type"] = "0"
        params["order_avoided"] = "true"
        val q = Wbi.sign(params, key)
        val root = runCatching {
            jsonText(Wbi.url("/x/space/wbi/arc/search", q), h, raw = true).jsonObject
        }.getOrElse { e ->
            com.yanchi.music.core.log.YLog.w(id, "空间投稿异常 mid=$mid ${e.javaClass.simpleName} ${e.message}")
            return SpacePage(null, null, spaceErrText(e))
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            com.yanchi.music.core.log.YLog.w(
                id, "空间投稿 mid=$mid pn=${page + 1} code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}",
            )
            return SpacePage(null, null, "code=$code ${root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()}".trim())
        }
        val total = root["data"]?.jsonObject?.get("page")?.jsonObject?.get("count")?.jsonPrimitive?.longOrNull
        val vlist = root["data"]?.jsonObject?.get("list")?.jsonObject?.get("vlist")?.jsonArray
            ?: return SpacePage(emptyList(), total, null)
        val list = vlist.mapNotNull { el ->
            val o = el.jsonObject
            val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val cover = o["pic"]?.jsonPrimitive?.contentOrNull
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            com.yanchi.music.data.model.MvItem(
                id = bvid,
                aid = o["aid"]?.jsonPrimitive?.longOrNull ?: 0L,
                cid = 0L,
                title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                author = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = cover,
                durationMs = parseDuration(o["length"]?.jsonPrimitive?.contentOrNull) ?: 0L,
                playCount = o["play"]?.jsonPrimitive?.longOrNull ?: 0L,
                likeCount = o["like"]?.jsonPrimitive?.longOrNull ?: 0L,
                authorMid = mid,
            )
        }.filter { it.title.isNotBlank() && !it.title.startsWith("已失效视频") }
        com.yanchi.music.core.log.YLog.i(id, "空间投稿 mid=$mid pn=${page + 1} -> ${list.size} 条")
        return SpacePage(list, total, null)
    }

    /**
     * 空间接口的头。
     *
     * **412 那条线（2026-12-28 宿主机 Chromium 138 单变量实测，与 App 内系统 WebView 同引擎）**：
     * 同一 URL、同一份 `w_rid`、同一 UA、同一 Referer 下只改 Cookie ——
     * `buvid3` + `buvid4` + `b_nut` → **HTTP 412**（WAF 的 HTML 风控页）；
     * 再加一条 `buvid_fp=<随机 32 hex>` → **200 / code=0 / vlist=20**。
     * 也就是说 `x/space/wbi/arc/search` 的 412 判据是「有没有 `buvid_fp`」，
     * 不是参数缺项、不是签名算错、也不是 Referer 写错（`space.bilibili.com/` 与 `/<mid>` 两种都试过，
     * 差别只在有没有这条 fp）。而 `acc/info` 对这条不敏感 —— 所以真机上「头像有、作品 412」是这么来的。
     *
     * 另外两条老门槛仍然算数：
     * 1. Cookie 必须是 spi 下发的真 `buvid3` + `buvid4`（自己拼的 `UUIDinfoc` 会 -352）；
     * 2. 查询参数要带 `dm_img_*` 那组指纹，见 [spaceFingerprint]。
     * 拿不到 buvid 就返回 null，让调用方报失败，不拿假 Cookie 硬打。
     */
    private suspend fun spaceHeaders(): Map<String, String>? {
        val id = Buvid.finger(mapOf("User-Agent" to UA, "Referer" to "https://www.bilibili.com/")) ?: return null
        return mapOf(
            "User-Agent" to UA,
            "Referer" to "https://space.bilibili.com/",
            "Origin" to "https://space.bilibili.com",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to "buvid3=${id.first}; buvid4=${id.second}; buvid_fp=${Buvid.fp()}; " +
                "b_nut=${System.currentTimeMillis() / 1000}",
        )
    }

    /**
     * 空间接口要求的那组「设备指纹」参数。
     *
     * 少任何一个都回 -352（风控校验失败）。值本身不用真——实测用固定的
     * `WebGL 1.0 (OpenGL ES 2.0 Chromium)` 这类串，服务端只校验格式和长度——
     * 但字段必须齐。`dm_img_inter` 是固定结构 JSON。
     */
    private fun spaceFingerprint(midKey: String, mid: String): MutableMap<String, String> = mutableMapOf(
        midKey to mid,
        "platform" to "web",
        "web_location" to "1550101",
        "dm_img_list" to "[]",
        "dm_img_str" to "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ",
        "dm_cover_img_str" to "QU5HTEUgKE5WSURJQSwgTlZJRElBIEdlRm9yY2UgR1RYIDEwNjAgNkdCIERpcmVjdDNEMTEgdnNfNV8wIHBzXzVfMCwgRDNEMTEpR29vZ2xlIEluYy4gKE5WSURJQS",
        "dm_img_inter" to "" + "{\"ds\":[],\"wh\":[0,0,0],\"of\":[0,0,0]}",
    )

    // ===== 视频社交：弹幕 / 评论 =====

    /** 先试裸 deflate（wbits=-15），不行再试 zlib 包头的 deflate */
    private fun inflate(bytes: ByteArray): ByteArray {
        for (nowrap in booleanArrayOf(true, false)) {
            try {
                val inf = java.util.zip.Inflater(nowrap)
                inf.setInput(bytes)
                val out = java.io.ByteArrayOutputStream(bytes.size * 4)
                val buf = ByteArray(8192)
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0) break
                    out.write(buf, 0, n)
                }
                inf.end()
                val r = out.toByteArray()
                if (r.isNotEmpty()) return r
            } catch (_: Exception) {
                // 换另一种窗口再试
            }
        }
        return bytes
    }

    /**
     * 弹幕：`x/v2/dm/web/seg.so?type=1&oid=<cid>&segment_index=<n>`（protobuf）。
     *
     * 为什么不用 `x/v1/dm/list.so`（XML）：那条接口里没有 `action` 字段，
     * 而 B 站现在的表情弹幕（`[前方高能]` 这类）全走 `picture:<url>` 发图片。
     * 实测（2026-12-15）8 个热门视频 4,515 条：XML 里 `[doge]` 出现 0 次，
     * seg.so 里字段 10（action）出现 18 次 —— 表情只活在 protobuf 里。
     *
     * 坑：**必须带 `type=1`**。不带只回 46 字节空壳（这也是之前误判「接口没了」的原因）。
     * 分段按 360 秒一段，最多取 6 段（36 分钟），够覆盖一般 MV；更长的视频只取前 6 段。
     */
    suspend fun danmaku(cid: Long, durationMs: Long = 0L): List<com.yanchi.music.data.model.DanmakuCue> = io {
        if (cid <= 0L) return@io emptyList()
        val segs = if (durationMs <= 0L) 1
        else ((durationMs + 359_999L) / 360_000L).toInt().coerceIn(1, 6)
        val out = ArrayList<com.yanchi.music.data.model.DanmakuCue>(2200)
        var images = 0
        for (seg in 1..segs) {
            val bytes = runCatching { fetchDanmakuSeg(cid, seg) }.getOrNull()
            if (bytes == null || bytes.size < 10) continue
            val elems = DanmakuProto.parseSegment(bytes)
            elems.forEach { e ->
                if (e.imageUrl != null) images++
                out += com.yanchi.music.data.model.DanmakuCue(e.timeMs, e.text, e.imageUrl)
            }
        }
        com.yanchi.music.core.log.YLog.i(id, "弹幕 seg cid=$cid 段=$segs -> ${out.size} 条（图片弹幕 $images 条）")
        out.sortedBy { it.timeMs }
    }

    /** seg.so 回的是裸 protobuf（首字节 0a 5d）；仍兜一层 gzip/deflate，别赌站点编码 */
    private suspend fun fetchDanmakuSeg(cid: Long, seg: Int): ByteArray = io {
        val url = "https://api.bilibili.com/x/v2/dm/web/seg.so?type=1&oid=$cid&segment_index=$seg"
        Http.call(url, playHeaders(), raw = true) { resp ->
            if (!resp.isSuccessful) throw Fails.http(id, resp.code)
            val bytes = resp.body.bytes()
            val enc = resp.header("Content-Encoding")?.lowercase().orEmpty()
            val plain = when {
                enc.contains("gzip") || (bytes.size > 2 && bytes[0].toInt() == 0x1f && bytes[1].toInt() == 0x8b) ->
                    java.util.zip.GZIPInputStream(bytes.inputStream()).readBytes()
                enc.contains("deflate") -> inflate(bytes)
                else -> bytes
            }
            com.yanchi.music.core.log.YLog.i(id, "弹幕 seg cid=$cid #$seg enc=${enc.ifBlank { "none" }} ${bytes.size}B")
            plain
        }
    }

    /**
     * 评论：`x/v2/reply?type=1&oid=<aid>&pn=&ps=&sort=2`（sort=2 按热度）。
     * 只读不写——发评论要登录 Cookie + csrf，这条链路现在没有登录态，不假装能发。
     */
    suspend fun comments(aid: Long, page: Int = 1, size: Int = 20): List<com.yanchi.music.data.model.VideoComment> =
        commentsPage(aid, page, size).list

    /** 按游标翻页（列表下拉到低的懒加载用这个，reply/main 的分页就是 next 游标） */
    suspend fun commentsCursor(aid: Long, cursor: Long, size: Int = 20): com.yanchi.music.data.model.CommentPage = io {
        if (aid <= 0L) return@io com.yanchi.music.data.model.CommentPage()
        val url = "https://api.bilibili.com/x/v2/reply/main".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1")
            .addQueryParameter("oid", aid.toString())
            .addQueryParameter("mode", "2")
            .addQueryParameter("next", cursor.toString())
            .addQueryParameter("ps", size.toString())
            .build()
        val headers = mapOf("User-Agent" to UA, "Referer" to "https://www.bilibili.com/")
        val rootJson = jsonText(url.toString(), headers, raw = true).jsonObject
        if (rootJson["code"]?.jsonPrimitive?.intOrNull != 0) {
            com.yanchi.music.core.log.YLog.w(id, "评论翻页 cursor=$cursor code=${rootJson["code"]}")
            return@io com.yanchi.music.data.model.CommentPage()
        }
        val data = rootJson["data"]?.jsonObject
        val cursorObj = data?.get("cursor") as? JsonObject
        val total = cursorObj?.get("all_count")?.jsonPrimitive?.longOrNull ?: 0L
        val next = cursorObj?.get("next")?.jsonPrimitive?.longOrNull ?: 0L
        val end = (cursorObj?.get("is_end")?.jsonPrimitive?.contentOrNull ?: "true").toBooleanStrictOrNull() ?: true
        val arr = data?.get("replies") as? JsonArray
            ?: return@io com.yanchi.music.data.model.CommentPage(emptyList(), total.toInt(), next, end)
        val list = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val member = o["member"] as? JsonObject
            com.yanchi.music.data.model.VideoComment(
                id = o["rpid_str"]?.jsonPrimitive?.contentOrNull
                    ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString() ?: return@mapNotNull null),
                user = member?.get("uname")?.jsonPrimitive?.contentOrNull.orEmpty(),
                userMid = member?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
                avatar = member?.get("avatar")?.jsonPrimitive?.contentOrNull?.let { if (it.startsWith("//")) "https:$it" else it },
                text = (o["content"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty(),
                likes = o["like"]?.jsonPrimitive?.intOrNull ?: 0,
                timeSec = o["ctime"]?.jsonPrimitive?.longOrNull ?: 0L,
                replyCount = o["rcount"]?.jsonPrimitive?.intOrNull ?: 0,
                rootId = o["rpid_str"]?.jsonPrimitive?.contentOrNull
                    ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString().orEmpty()),
                emotes = emotesOf(o),
            )
        }.filter { it.text.isNotBlank() }
        com.yanchi.music.core.log.YLog.i(id, "评论翻页 cursor=$cursor -> ${list.size} 条 / 共 $total")
        com.yanchi.music.data.model.CommentPage(list, total.toInt(), next, end)
    }

    /** 评论（首页 + 总数）。`x/v2/reply` 免登录只回 3 条热门，`reply/main&mode=2` 才给整页 + all_count */
    suspend fun commentsPage(aid: Long, page: Int = 1, size: Int = 20): com.yanchi.music.data.model.CommentPage = io {
        if (aid <= 0L) return@io com.yanchi.music.data.model.CommentPage(emptyList(), 0, 0L, true)
        val url = "https://api.bilibili.com/x/v2/reply/main".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1")
            .addQueryParameter("oid", aid.toString())
            .addQueryParameter("mode", "2")
            .addQueryParameter("next", "0")
            .addQueryParameter("ps", size.toString())
            .apply { if (page > 1) addQueryParameter("pn", page.toString()) }
            .build()
        // 评论这条不能带 buvid3：实测带 Cookie 只回 3 条「热门」，不带才给一整页（17–19 条）
        val headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://www.bilibili.com/",
        )
        val root = jsonText(url.toString(), headers, raw = true).jsonObject
        if (root["code"]?.jsonPrimitive?.intOrNull != 0) {
            com.yanchi.music.core.log.YLog.w(id, "评论 aid=$aid code=${root["code"]} ${root["message"]?.jsonPrimitive?.contentOrNull}")
            return@io com.yanchi.music.data.model.CommentPage(emptyList(), 0, 0L, true)
        }
        val data = root["data"]?.jsonObject
        val cursor = data?.get("cursor") as? JsonObject
        val total = cursor?.get("all_count")?.jsonPrimitive?.longOrNull ?: 0L
        val next = cursor?.get("next")?.jsonPrimitive?.longOrNull ?: 0L
        val end = (cursor?.get("is_end")?.jsonPrimitive?.contentOrNull ?: "true").toBooleanStrictOrNull() ?: true
        com.yanchi.music.core.log.YLog.i(id, "评论游标 next=$next is_end=$end total=$total")
        val arr = data?.get("replies") as? JsonArray ?: return@io com.yanchi.music.data.model.CommentPage(emptyList(), total.toInt(), next, end)
        val list = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val member = o["member"] as? JsonObject
            com.yanchi.music.data.model.VideoComment(
                id = o["rpid_str"]?.jsonPrimitive?.contentOrNull ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString() ?: return@mapNotNull null),
                user = member?.get("uname")?.jsonPrimitive?.contentOrNull.orEmpty(),
                userMid = member?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
                avatar = member?.get("avatar")?.jsonPrimitive?.contentOrNull?.let { if (it.startsWith("//")) "https:$it" else it },
                text = (o["content"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty(),
                likes = o["like"]?.jsonPrimitive?.intOrNull ?: 0,
                timeSec = o["ctime"]?.jsonPrimitive?.longOrNull ?: 0L,
                replyCount = o["rcount"]?.jsonPrimitive?.intOrNull ?: 0,
                rootId = o["rpid_str"]?.jsonPrimitive?.contentOrNull
                    ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString().orEmpty()),
                emotes = emotesOf(o),
            )
        }.filter { it.text.isNotBlank() }
        com.yanchi.music.core.log.YLog.i(id, "评论 aid=$aid -> ${list.size} 条 / 共 $total")
        com.yanchi.music.data.model.CommentPage(list, total.toInt(), next, end)
    }

    /**
     * 子回复（「展开 N 条回复」那一层）：`x/v2/reply/reply?type=1&oid=<aid>&root=<rpid>&pn=&ps=`。
     * 实测（2026-12-13 16:2x）免登录可用，返回 code=0 + page.count。
     */
    suspend fun subReplies(aid: Long, root: String, page: Int = 1, size: Int = 10): com.yanchi.music.data.model.CommentPage = io {
        if (aid <= 0L || root.isBlank()) return@io com.yanchi.music.data.model.CommentPage()
        val url = "https://api.bilibili.com/x/v2/reply/reply".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1")
            .addQueryParameter("oid", aid.toString())
            .addQueryParameter("root", root)
            .addQueryParameter("pn", page.toString())
            .addQueryParameter("ps", size.toString())
            .addQueryParameter("sort", "2")
            .build()
        val headers = mapOf("User-Agent" to UA, "Referer" to "https://www.bilibili.com/")
        val rootJson = jsonText(url.toString(), headers, raw = true).jsonObject
        if (rootJson["code"]?.jsonPrimitive?.intOrNull != 0) {
            com.yanchi.music.core.log.YLog.w(id, "子回复 root=$root code=${rootJson["code"]}")
            return@io com.yanchi.music.data.model.CommentPage()
        }
        val data = rootJson["data"]?.jsonObject
        val total = (data?.get("page") as? JsonObject)?.get("count")?.jsonPrimitive?.intOrNull ?: 0
        val arr = data?.get("replies") as? JsonArray
            ?: return@io com.yanchi.music.data.model.CommentPage(emptyList(), total, 0L, true)
        val list = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val member = o["member"] as? JsonObject
            com.yanchi.music.data.model.VideoComment(
                id = o["rpid_str"]?.jsonPrimitive?.contentOrNull
                    ?: (o["rpid"]?.jsonPrimitive?.longOrNull?.toString() ?: return@mapNotNull null),
                user = member?.get("uname")?.jsonPrimitive?.contentOrNull.orEmpty(),
                userMid = member?.get("mid")?.jsonPrimitive?.longOrNull ?: 0L,
                avatar = member?.get("avatar")?.jsonPrimitive?.contentOrNull?.let { if (it.startsWith("//")) "https:$it" else it },
                text = (o["content"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty(),
                likes = o["like"]?.jsonPrimitive?.intOrNull ?: 0,
                timeSec = o["ctime"]?.jsonPrimitive?.longOrNull ?: 0L,
                replyCount = o["rcount"]?.jsonPrimitive?.intOrNull ?: 0,
                emotes = emotesOf(o),
            )
        }.filter { it.text.isNotBlank() }
        com.yanchi.music.core.log.YLog.i(id, "子回复 root=$root -> ${list.size} 条 / 共 $total")
        com.yanchi.music.data.model.CommentPage(list, total, 0L, list.size >= total)
    }


    /**
     * 正文表情真图：`content.emote` 是个 map，键就是正文里的码（`[笑哭]`），
     * 值里有 `text` / `url`。只取接口真给的两样，尺寸不要（渲染端按字号算）。
     * 拿不到就是空表 —— 调用处据此退回「码原样显示」，不许自己编图。
     */
    private fun emotesOf(o: JsonObject): Map<String, String> {
        val content = o["content"] as? JsonObject ?: return emptyMap()
        val emote = content["emote"] as? JsonObject ?: return emptyMap()
        if (emote.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in emote) {
            val obj = v as? JsonObject ?: continue
            val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
            val code = obj["text"]?.jsonPrimitive?.contentOrNull ?: k
            out[code] = if (url.startsWith("//")) "https:$url" else url
        }
        return out
    }
}