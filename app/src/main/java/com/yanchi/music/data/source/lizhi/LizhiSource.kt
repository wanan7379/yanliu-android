package com.yanchi.music.data.source.lizhi

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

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
class LizhiSource : MusicSource {
    override val id = "lizhi"
    override val displayName = "荔枝FM"

    private val json = Json { ignoreUnknownKeys = true }

    /** 主播流轮换用的词，都是站内真实高频词（搜出来的都是主播/节目） */
    private val HOST_WORDS = listOf(
        "粤语", "情感", "夜听", "音乐", "故事", "新闻",
        "脱口秀", "国风", "播客", "评书", "读书", "相声",
    )

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    private fun getJson(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", mobileUa)
            .header("Referer", "https://m.lizhi.fm/")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        com.yanchi.music.core.network.Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://m.lizhi.fm/vodapi/search/voice".toHttpUrl().newBuilder()
                .addQueryParameter("deviceId", "h5-b6ef91a9-3dbb-c716-1fdd-43ba08851150")
                .addQueryParameter("keywords", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("receiptData", "")
                .build().toString()
            val body = runCatching { getJson(url) }.getOrElse {
                YLog.w(id, "搜索失败: ${it.message}")
                return@withContext emptyList()
            }
            val arr = runCatching {
                json.parseToJsonElement(body).jsonObject["data"] as? JsonArray
            }.getOrNull() ?: run {
                YLog.w(id, "返回结构不认识: ${body.take(120)}")
                return@withContext emptyList()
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

    private fun getHtml(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", mobileUa)
            .header("Referer", "https://www.lizhi.fm/")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        com.yanchi.music.core.network.Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    /**
     * 发现页「电台」分类：主播列表。
     *
     * 荔枝没有「全站主播榜」接口（/vodapi/search/user、recommend/user、voice/hot 全是 404 或 4000），
     * 能用的只有 `search/voice` 里每条结果附带的 userInfo。所以这里用一批真实热门词轮流搜索、
     * 把 userInfo 去重拼成主播流：page 决定取哪两个词，往下滑就换词，等于「换一批主播」。
     */
    suspend fun hostFeed(page: Int, limit: Int = 12): List<AlbumHit> =
        withContext(Dispatchers.IO) {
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
        withContext(Dispatchers.IO) {
            val url = "https://m.lizhi.fm/vodapi/search/voice".toHttpUrl().newBuilder()
                .addQueryParameter("deviceId", "h5-b6ef91a9-3dbb-c716-1fdd-43ba08851150")
                .addQueryParameter("keywords", keyword)
                .addQueryParameter("page", "1")
                .addQueryParameter("receiptData", "")
                .build().toString()
            val body = runCatching { getJson(url) }.getOrElse {
                YLog.w(id, "主播聚合失败: ${it.message}")
                return@withContext emptyList()
            }
            val arr = runCatching {
                json.parseToJsonElement(body).jsonObject["data"] as? JsonArray
            }.getOrNull() ?: return@withContext emptyList()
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
                        kind = "radio",
                    )
                }
                .distinctBy { it.id }
                .take(limit)
            YLog.i(id, "主播卡 $keyword -> ${hosts.size} 个: ${hosts.map { it.name }.joinToString("/")}")
            hosts
        }

    /**
     * 主播页：GET https://www.lizhi.fm/user/<userId>，页面里是 Next.js 的序列化数据，
     * 剥出 {"total":N,"list":[{voiceId, name, cover, duration, voiceTrack, payFlag, userInfo}]}。
     *
     * 实测 2026-12-10：免登录 200（约 220KB），首屏给 10 集，`?page=2` 拿到的还是同一批，
     * 分页没生效，所以 total 与列表条数会差很远，note 里如实写出来。
     */
    suspend fun hostDetail(userId: String): AlbumDetail? = withContext(Dispatchers.IO) {
        val html = runCatching { getHtml("https://www.lizhi.fm/user/$userId") }.getOrElse {
            YLog.w(id, "主播页拉取失败: ${it.message}")
            return@withContext null
        }
        val hit = html.indexOf("\\\"total\\\":")
        if (hit < 0) {
            YLog.w(id, "主播页里没找到序列化数据: ${html.length}B")
            return@withContext null
        }
        var start = hit
        while (start > 0 && html[start] != '{') start--
        var depth = 0
        var end = -1
        for (j in start until minOf(html.length, start + 300_000)) {
            when (html[j]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) { end = j + 1; break }
                }
            }
        }
        if (end < 0) return@withContext null
        val raw = html.substring(start, end).replace("\\\"", "\"")
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
            YLog.w(id, "主播页 JSON 解析失败: ${it.message}")
            return@withContext null
        }
        val total = obj["total"]?.jsonPrimitive?.longOrNull ?: 0L
        val list = obj["list"] as? JsonArray ?: return@withContext null
        val songs = list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val vid = o["voiceId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val paid = (o["payFlag"]?.jsonPrimitive?.intOrNull ?: 0) != 0
            val track = o["voiceTrack"]?.jsonPrimitive?.contentOrNull.orEmpty()
            Song(
                id = vid, sourceId = id,
                title = if (paid) "$name（付费）" else name,
                artist = (o["userInfo"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                album = "播客",
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
                durationMs = (o["duration"]?.jsonPrimitive?.intOrNull ?: 0).toLong() * 1000L,
                extra = track.replace("http://", "https://"),
            )
        }
        if (songs.isEmpty()) return@withContext null
        AlbumDetail(
            id = userId,
            name = songs.first().artist.ifBlank { "荔枝主播" },
            coverUrl = songs.first().coverUrl,
            artist = "荔枝FM",
            sourceId = id,
            kind = "radio",
            description = "",
            totalCount = total,
            songs = songs,
            note = if (total > songs.size) "共 $total 集，网页版只放首屏 ${songs.size} 集，往后翻的接口要多带参数，暂时没打" else "",
        )
    }

    /** 搜索里已经带回 trackUrl 就直接用；没有再查一次 voice/info */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            var url = song.extra
            if (url.isBlank()) {
                val info = runCatching { getJson("https://m.lizhi.fm/vodapi/voice/info/${song.id}") }
                    .getOrDefault("")
                url = runCatching {
                    val root = json.parseToJsonElement(info).jsonObject
                    val uv = ((root["data"] as? JsonObject)?.get("userVoice")) as? JsonObject
                    val prop = uv?.get("voicePlayProperty") as? JsonObject
                    prop?.get("trackUrl")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.getOrDefault("")
            }
            if (url.isBlank()) {
                YLog.w(id, "没拿到播放地址: ${song.title}")
                return@withContext null
            }
            StreamInfo(
                url = url.replace("http://", "https://"),
                quality = Quality.HIGH, sizeBytes = 0L, format = "mp3",
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
