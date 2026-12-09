package com.yanchi.music.data.source.lizhi

import com.yanchi.music.core.log.YLog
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
