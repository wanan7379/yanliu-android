package com.yanchi.music.data.source.lizhi

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 荔枝 FM：电台/播客，走「电台」分类，不混进歌曲结果。
 *
 * 实测 2026-12-09：
 *  - 搜索接口 https://m.lizhi.fm/vodapi/search/voice?deviceId=&keywords=&page=&receiptData=
 *    必须用手机 UA（iPhone Safari 或 Android Chrome 都行），用桌面 UA 直接 403。
 *  - 返回 data[] 里 voiceInfo.name / voiceId / duration(秒) / imageUrl，userInfo.name 是主播，
 *    voicePlayProperty.trackUrl 直接就是可播地址；实测 https://cdn5.lizhi.fm/...hd.mp3 Range 返回 206 audio/mpeg。
 *  - 免登录可用，不需要 Cookie。
 */
class LizhiSource : HttpSource() {
    override val id = "lizhi"
    override val displayName = "荔枝FM"
    override val spec = SourceSpec(
        id = "lizhi",
        displayName = "荔枝FM",
        group = SourceSpec.GROUP_OTHER,
        note = "手机站 UA 才给 200；主播页改走 m.lizhi.fm",
        musicdlClient = "LizhiMusicClient",
        probeUrl = "https://www.lizhi.fm",
        login = true,
    )
    override val kinds: Set<MediaKind> = setOf(MediaKind.RADIO)
    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int): List<com.yanchi.music.data.model.AlbumHit> =
        if (kind == MediaKind.RADIO) searchHosts(keyword, size) else emptyList()


    /** 主播流轮换用的词，都是站内真实高频词（搜出来的都是主播/节目） */
    private val HOST_WORDS = listOf(
        "粤语", "情感", "夜听", "音乐", "故事", "新闻",
        "脱口秀", "国风", "播客", "评书", "读书", "相声",
    )

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    /**
     * @param desktop true 时用桌面 Chrome UA。
     * 荔枝的 UA 风控是**按接口分别**判的：`m.lizhi.fm/vodapi/…` 这一类桌面 UA 全放行
     * （实测 2026-12-12：Windows Chrome 134 对 user/voice/info 都 200），
     * 而部分安卓 Chrome 版本会在 voice/info 上 403、另一部分在 user 上 403，跟着版本漂。
     * 网页 `www.lizhi.fm` 反过来：桌面 UA 直接 403，必须手机 UA。所以两条路径不能共用一个 UA。
     */
    private suspend fun getJson(url: String, desktop: Boolean = false): String = text(
        url,
        mapOf(
            "User-Agent" to if (desktop) com.yanchi.music.core.network.Http.UA else mobileUa,
            "Referer" to "https://m.lizhi.fm/",
            "Accept" to "application/json, text/plain, */*",
        ),
        raw = true,
    )

    override fun supportedQualities(): List<Quality> = listOf(Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://m.lizhi.fm/vodapi/search/voice".toHttpUrl().newBuilder()
                .addQueryParameter("deviceId", "h5-b6ef91a9-3dbb-c716-1fdd-43ba08851150")
                .addQueryParameter("keywords", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("receiptData", "")
                .build().toString()
            val body = Fails.guard { getJson(url) }
            val arr = runCatching {
                AppJson.parseToJsonElement(body).jsonObject["data"] as? JsonArray
            }.getOrNull() ?: run {
                YLog.w(id, "返回结构不认识: ${body.take(120)}")
                return@io emptyList()
            }
            val out = arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
                val info = o["voiceInfo"] as? JsonObject ?: return@mapNotNull null
                val voiceId = info["voiceId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = info["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val seconds = info["duration"]?.jsonPrimitive?.intOrNull ?: 0
                val cover = info["imageUrl"]?.jsonPrimitive?.contentOrNull
                val jockey = (o["userInfo"] as? JsonObject)
                    ?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                val track = (o["voicePlayProperty"] as? JsonObject)
                    ?.get("trackUrl")?.jsonPrimitive?.contentOrNull.orEmpty()
                Song(
                    id = voiceId, sourceId = voiceId, title = name.trim(),
                    artist = jockey.trim().ifBlank { "荔枝FM" },
                    album = "播客", coverUrl = cover,
                    durationMs = seconds.toLong() * 1000L,
                    extra = track.replace("http://", "https://"),
                )
            }
            YLog.i(id, "搜索 $keyword -> ${out.size} 条")
            out.take(size)
        }

    private suspend fun getHtml(url: String): String = text(
        url,
        mapOf(
            "User-Agent" to mobileUa,
            "Referer" to "https://www.lizhi.fm/",
            "Accept" to "text/html,application/xhtml+xml",
        ),
        raw = true,
    )

    /**
     * 发现页「电台」分类：主播列表。
     *
     * 荔枝没有「全站主播榜」接口（/vodapi/search/user、recommend/user、voice/hot 全是 404 或 4000），
     * 能用的只有 `search/voice` 里每条结果附带的 userInfo。所以这里用一批真实热门词轮流搜索、
     * 把 userInfo 去重拼成主播流：page 决定取哪两个词，往下滑就换词，等于「换一批主播」。
     */
    suspend fun hostFeed(page: Int, limit: Int = 12): List<AlbumHit> =
        io {
            val words = HOST_WORDS
            val idx = (page * 2) % words.size
            val batch = listOf(words[idx], words[(idx + 1) % words.size])
            val out = LinkedHashMap<String, AlbumHit>()
            batch.forEach { w ->
                searchHosts(w, limit).forEach { if (out[it.id] == null) out[it.id] = it }
            }
            YLog.i(id, "主播流 page=$page 词=${batch.joinToString("/")} -> ${out.size} 个")
            out.values.toList()
        }

    /**
     * 主播卡：电台 tab 顶部的「电台专辑」。
     *
     * 荔枝没有 search/user 接口（实测 /vodapi/search/user 回「未找到信息」），
     * 所以只能从 search/voice 的每条结果里把 userInfo 摘出来，按 userId 去重聚合：
     * 主播名当标题、头像当封面、fansCnt 当副标题、audioNum 当节目数。
     * 这里给的是「搜这个词命中的主播」，不是全站主播榜，页面上照这个说。
     */
    suspend fun searchHosts(keyword: String, limit: Int = 6): List<AlbumHit> =
        io {
            val url = "https://m.lizhi.fm/vodapi/search/voice".toHttpUrl().newBuilder()
                .addQueryParameter("deviceId", "h5-b6ef91a9-3dbb-c716-1fdd-43ba08851150")
                .addQueryParameter("keywords", keyword)
                .addQueryParameter("page", "1")
                .addQueryParameter("receiptData", "")
                .build().toString()
            val body = Fails.guard { getJson(url) }
            val arr = runCatching {
                AppJson.parseToJsonElement(body).jsonObject["data"] as? JsonArray
            }.getOrNull() ?: return@io emptyList()
            val hosts = arr.mapNotNull { it as? JsonObject }
                .mapNotNull { o -> (o["userInfo"] as? JsonObject) }
                .mapNotNull { u ->
                    val uid = u["userId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val name = u["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (name.isBlank()) return@mapNotNull null
                    AlbumHit(
                        id = uid,
                        name = name,
                        coverUrl = u["photo"]?.jsonPrimitive?.contentOrNull,
                        artist = u["fansCnt"]?.jsonPrimitive?.longOrNull?.let {
                            if (it >= 10000) "粉丝 ${it / 10000}.${it % 10000 / 1000}万" else "粉丝 $it"
                        }.orEmpty(),
                        size = u["audioNum"]?.jsonPrimitive?.longOrNull ?: 0L,
                        sourceId = id,
                        // 主播不是直播频率：点进去是「主播详情 + 他的节目列表」，
                        // 之前写成 radio，被当成蜻蜓直播流开播，结果既没进播放页也没出声
                        kind = "host",
                    )
                }
                .distinctBy { it.id }
                .take(limit)
            YLog.i(id, "主播卡 $keyword -> ${hosts.size} 个: ${hosts.map { it.name }.joinToString("/")}")
            hosts
        }

    /**
     * 主播页：GET https://m.lizhi.fm/vodapi/user/<userId>，返回 JSON。
     *
     * 实测 2026-12-12：网页版 `www.lizhi.fm/user/<id>` 已经改版成 Next.js App Router 的空壳
     * （免登录 200、约 19.5KB，整页里连 voiceId 都没有，更没有 total），原来剥网页序列化数据的
     * 做法当天就失效了，日志表现为「主播页里没找到序列化数据: 19305B」。
     * 手机站 `vodapi/user/<id>` 仍然给 10 条 `data[].voiceInfo`，且 `page` 参数无效（翻页还是同一批）。
     * 播放地址不在这里塞：曲目 extra 留空，交给 resolveStream 走 `vodapi/voice/info/<id>` 现取。
     */
    suspend fun hostDetail(userId: String): AlbumDetail? = io {
        val body = runCatching { getJson("https://m.lizhi.fm/vodapi/user/$userId", desktop = true) }.getOrElse {
            YLog.w(id, "主播页拉取失败: ${it.message}")
            return@io null
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrElse {
            YLog.w(id, "主播页 JSON 解析失败: ${it.message}")
            return@io null
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w(id, "主播页接口回 code=$code msg=${root["msg"]}")
            return@io null
        }
        val list = root["data"] as? JsonArray
        if (list == null || list.isEmpty()) {
            YLog.w(id, "主播页没给节目: $userId")
            return@io null
        }
        val hostName = ((list.firstOrNull() as? JsonObject)?.get("userInfo") as? JsonObject)
            ?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val songs = list.mapNotNull { el ->
            val vi = (el as? JsonObject)?.get("voiceInfo") as? JsonObject ?: return@mapNotNull null
            val vid = vi["voiceId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = vi["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            Song(
                id = vid, sourceId = id,
                title = name,
                artist = hostName.ifBlank { "荔枝主播" },
                album = "播客",
                coverUrl = vi["imageUrl"]?.jsonPrimitive?.contentOrNull,
                durationMs = (vi["duration"]?.jsonPrimitive?.intOrNull ?: 0).toLong() * 1000L,
                // 留空：resolveStream 发现 extra 为空就去 voice/info 现取 trackUrl
                extra = "",
            )
        }
        if (songs.isEmpty()) {
            YLog.w(id, "主播页 10 条里一条曲目都没解析出来: $userId")
            return@io null
        }
        YLog.i(id, "主播页 $userId -> ${songs.size} 集（${hostName}）")
        AlbumDetail(
            id = userId,
            name = hostName.ifBlank { "荔枝主播" },
            coverUrl = songs.first().coverUrl,
            artist = "荔枝FM",
            sourceId = id,
            kind = "host",
            description = "",
            totalCount = songs.size.toLong(),
            songs = songs,
            note = "接口只给首屏 ${songs.size} 集，page 参数无效；更多集只能去 App 里看",
        )
    }

    /** 搜索里已经带回 trackUrl 就直接用；没有再查一次 voice/info */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            var url = song.extra
            if (url.isBlank()) {
                val info = runCatching { getJson("https://m.lizhi.fm/vodapi/voice/info/${song.id}", desktop = true) }
                    .getOrDefault("")
                url = runCatching {
                    val root = AppJson.parseToJsonElement(info).jsonObject
                    val uv = ((root["data"] as? JsonObject)?.get("userVoice")) as? JsonObject
                    val prop = uv?.get("voicePlayProperty") as? JsonObject
                    prop?.get("trackUrl")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.getOrDefault("")
            }
            if (url.isBlank()) {
                YLog.w(id, "没拿到播放地址: ${song.title}")
                return@io null
            }
            StreamInfo(
                url = url.replace("http://", "https://"),
                quality = Quality.HIGH, sizeBytes = 0L, format = "mp3",
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
