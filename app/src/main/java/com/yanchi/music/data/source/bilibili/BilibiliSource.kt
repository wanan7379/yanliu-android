package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.UUID

/**
 * B 站音频源。
 *
 * 搜索走 web-interface/search/type?videos，音频走 playurl 的 dash.audio（m4s，纯音频）。
 * CDN 校验 UA/Referer/Cookie，所以播放头必须与取流请求一致，靠 PlaybackHeaders 带下去。
 * 无歌词（B 站视频没有 LRC，字幕另说），返回 null。
 */
class BilibiliSource : MusicSource {
    override val id = "bilibili"
    override val displayName = "B站"

    private val json = Json { ignoreUnknownKeys = true }

    /** 一次进程内固定的指纹，搜索与取流共用，避免两次请求对不上被风控 */
    private val buvid: String = UUID.randomUUID().toString().replace("-", "").uppercase() + "infoc"

    private fun searchHeaders() = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.bilibili.com/",
        "Cookie" to AuthHeaders.cookie("https://www.bilibili.com", "buvid3=$buvid"),
    )

    /** 播放头：CDN 认这一套，和 searchHeaders 保持一致 */
    private fun playHeaders() = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.bilibili.com/",
        "Origin" to "https://www.bilibili.com",
        "Cookie" to AuthHeaders.cookie("https://www.bilibili.com", "buvid3=$buvid"),
    )

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://api.bilibili.com/x/web-interface/search/type"
                .toHttpUrl().newBuilder()
                .addQueryParameter("search_type", "video")
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .build()

            val req = Request.Builder().url(url).get().apply {
                searchHeaders().forEach { (k, v) -> header(k, v) }
            }.build()

            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@withContext emptyList()
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList()
                val items = root["data"]?.jsonObject?.get("result")?.jsonArray
                    ?: return@withContext emptyList()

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
        withContext(Dispatchers.IO) {
            val cid = fetchCid(song.id) ?: return@withContext null
            val url = "https://api.bilibili.com/x/player/playurl".toHttpUrl().newBuilder()
                .addQueryParameter("bvid", song.id)
                .addQueryParameter("cid", cid.toString())
                .addQueryParameter("fnval", "16")
                .addQueryParameter("fourk", "1")
                .build()
            val req = Request.Builder().url(url).get().apply {
                searchHeaders().forEach { (k, v) -> header(k, v) }
            }.build()

            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@withContext null
                val audios = root["data"]?.jsonObject?.get("dash")?.jsonObject
                    ?.get("audio")?.jsonArray
                    ?: return@withContext null
                val best = audios.map { it.jsonObject }
                    .maxByOrNull { it["bandwidth"]?.jsonPrimitive?.longOrNull ?: 0L }
                    ?: return@withContext null
                val streamUrl = best["baseUrl"]?.jsonPrimitive?.contentOrNull
                    ?: best["base_url"]?.jsonPrimitive?.contentOrNull
                    ?: return@withContext null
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
        withContext(Dispatchers.IO) {
            val url = "https://api.bilibili.com/x/web-interface/search/type"
                .toHttpUrl().newBuilder()
                .addQueryParameter("search_type", "video")
                .addQueryParameter("keyword", if (appendMvSuffix) "$keyword MV" else keyword)
                .addQueryParameter("page", page.toString())
                .addQueryParameter("page_size", limit.toString())
                .build()
            val req = Request.Builder().url(url).get().apply {
                searchHeaders().forEach { (k, v) -> header(k, v) }
            }.build()
            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@withContext emptyList()
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList()
                val items = root["data"]?.jsonObject?.get("result")?.jsonArray
                    ?: return@withContext emptyList()
                items.mapNotNull { el ->
                    val o = el.jsonObject
                    val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    if (title.isBlank()) return@mapNotNull null
                    MvItem(
                        id = bvid,
                        title = title,
                        author = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull
                            ?.let { if (it.startsWith("//")) "https:$it" else it },
                        durationMs = parseDuration(o["duration"]?.jsonPrimitive?.contentOrNull) ?: 0L,
                        playCount = o["play"]?.jsonPrimitive?.longOrNull ?: 0L,
                        sourceId = id,
                    )
                }.distinctBy { it.id }.take(limit)
            }
        }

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
    suspend fun mvFeed(page: Int, size: Int = 20): List<MvItem> = withContext(Dispatchers.IO) {
        val url = if (page <= 0) {
            "https://api.bilibili.com/x/web-interface/ranking/v2?rid=3&type=all"
        } else {
            "https://api.bilibili.com/x/web-interface/newlist?rid=3&ps=$size&pn=$page"
        }
        val req = Request.Builder().url(url).get().apply {
            searchHeaders().forEach { (k, v) -> header(k, v) }
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                .getOrNull() ?: return@withContext emptyList()
            if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList()
            val data = root["data"]?.jsonObject ?: return@withContext emptyList()
            val arr = (data["list"] as? JsonArray) ?: (data["archives"] as? JsonArray) ?: return@withContext emptyList()
            arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
                val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val seconds = o["duration"]?.jsonPrimitive?.intOrNull ?: 0
                MvItem(
                    id = bvid,
                    title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                    author = (o["owner"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull,
                    durationMs = seconds.toLong() * 1000,
                    playCount = ((o["stat"] as? JsonObject)?.get("view")?.jsonPrimitive?.longOrNull) ?: 0L,
                    sourceId = id,
                )
            }
        }
    }

    /**
     * 视频流（发现页「视频」栏，上下滑那种）用的综合热门。
     *
     * 实测用的 `x/web-interface/popular?ps=&pn=`，返回 data.list（bvid/title/owner/pic/duration/stat.view），
     * 和 mvFeed 的字段一致，所以共用一套解析。pn 从 1 开始，返回空即到底。
     */
    suspend fun videoFeed(page: Int, size: Int = 20): List<MvItem> = withContext(Dispatchers.IO) {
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
        merged.distinctBy { it.id }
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
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).get().apply {
                searchHeaders().forEach { (k, v) -> header(k, v) }
            }.build()
            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList<MvItem>()
                val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                    .getOrNull() ?: return@withContext emptyList<MvItem>()
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList<MvItem>()
                val data = root["data"]?.jsonObject ?: return@withContext emptyList<MvItem>()
                val arr = pick(data) ?: return@withContext emptyList<MvItem>()
                arr.mapNotNull { it as? JsonObject }.mapNotNull { toMvItem(it) }
            }
        }

    private fun toMvItem(o: JsonObject): MvItem? {
        val bvid = o["bvid"]?.jsonPrimitive?.contentOrNull ?: return null
        val seconds = o["duration"]?.jsonPrimitive?.intOrNull ?: 0
        return MvItem(
            id = bvid,
            title = cleanTitle(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()),
            author = (o["owner"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull,
            durationMs = seconds.toLong() * 1000,
            playCount = ((o["stat"] as? JsonObject)?.get("view")?.jsonPrimitive?.longOrNull) ?: 0L,
            sourceId = id,
        )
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
    suspend fun mvStream(bvid: String): MvStream? = withContext(Dispatchers.IO) {
        val cid = fetchCid(bvid) ?: return@withContext null
        val url = "https://api.bilibili.com/x/player/playurl".toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid)
            .addQueryParameter("cid", cid.toString())
            .addQueryParameter("fnval", "16")
            .addQueryParameter("fourk", "1")
            .build()
        val req = Request.Builder().url(url).get().apply {
            searchHeaders().forEach { (k, v) -> header(k, v) }
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                .getOrNull() ?: return@withContext null
            if (root["code"]?.jsonPrimitive?.intOrNull != 0) {
                com.yanchi.music.core.log.YLog.w(id, "MV playurl code=${root["code"]} ${root["message"]}")
                return@withContext null
            }
            val data = root["data"]?.jsonObject ?: return@withContext null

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
                val videoUrl = bestVideo?.get("baseUrl")?.jsonPrimitive?.contentOrNull
                    ?: bestVideo?.get("base_url")?.jsonPrimitive?.contentOrNull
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
                                audioUrl = bestAudio?.get("baseUrl")?.jsonPrimitive?.contentOrNull
                                    ?: bestAudio?.get("base_url")?.jsonPrimitive?.contentOrNull,
                            )
                        }
                    com.yanchi.music.core.log.YLog.i(
                        id,
                        "MV dash $bvid -> video=${videos.size} 路最高 $label，audio=${audios.size} 路",
                    )
                    return@withContext MvStream(
                        videoUrl = videoUrl,
                        audioUrl = bestAudio?.get("baseUrl")?.jsonPrimitive?.contentOrNull
                            ?: bestAudio?.get("base_url")?.jsonPrimitive?.contentOrNull,
                        label = label,
                        headers = playHeaders(),
                        variants = variantList,
                    )
                }
            }

            // 退回 durl（音视频合一的老格式）
            val durl = data["durl"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("url")?.jsonPrimitive?.contentOrNull ?: return@withContext null
            val q = data["quality"]?.jsonPrimitive?.intOrNull ?: 16
            com.yanchi.music.core.log.YLog.i(id, "MV durl $bvid -> quality=$q")
            MvStream(
                videoUrl = durl,
                audioUrl = null,
                label = if (q == 16) "360P" else "${q}P",
                headers = playHeaders(),
            )
        }
    }

    private fun fetchCid(bvid: String): Long? {
        val url = "https://api.bilibili.com/x/player/pagelist".toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid)
            .build()
        val req = Request.Builder().url(url).get().apply {
            searchHeaders().forEach { (k, v) -> header(k, v) }
        }.build()
        return Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }
                .getOrNull() ?: return@use null
            root["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("cid")?.jsonPrimitive?.longOrNull
        }
    }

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
}
