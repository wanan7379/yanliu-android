package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
    }
}
