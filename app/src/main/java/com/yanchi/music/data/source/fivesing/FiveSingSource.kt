package com.yanchi.music.data.source.fivesing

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

/**
 * 5sing（musicdl 的 FiveSingMusicClient）。
 *
 * 实测（2026-12-09）：这一站**没有签名**，也不需要账号。
 *  搜索 GET search.5sing.kugou.com/home/json?keyword&sort=1&page&filter=0&type=0
 *       → list[] { songId, songName, singer, typeEname(bz/fc/yc), ext }
 *  取流 GET mobileapi.5sing.kugou.com/song/getSongUrl?songid&songtype=<typeEname>
 *       → code 1000，data 里 squrl(320k) / hqurl / lqurl 三档，直链落在酷狗 BSS
 *      实测下到的文件是 320kbps / 44.1kHz / 立体声 MP3。
 *  歌词 GET newget?songid&songtype&songfields&userfields → data.dynamicWords
 */
class FiveSingSource : MusicSource {
    override val id = "fivesing"
    override val displayName = "5sing"

    private val json = Json { ignoreUnknownKeys = true }

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to "https://5sing.kugou.com/",
        "Accept" to "application/json, text/plain, */*",
    )

    private fun get(url: String): String {
        val req = Request.Builder().url(url).apply {
            headers().forEach { (k, v) -> header(k, v) }
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    /** typeEname 跟着 song 走：bz 伴奏 / fc 翻唱 / yc 原创 */
    private fun typeOf(song: Song): String = song.extra.ifBlank { "yc" }

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "http://search.5sing.kugou.com/home/json".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("sort", "1")
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("filter", "0")
                .addQueryParameter("type", "0")
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            val list = root["list"]?.jsonArray ?: return@withContext emptyList()
            list.take(size).mapNotNull { el ->
                val o = el.jsonObject
                val sid = o.str("songId") ?: o["songId"]?.jsonPrimitive?.intOrNull?.toString()
                ?: return@mapNotNull null
                Song(
                    id = sid,
                    sourceId = id,
                    title = o.str("songName") ?: return@mapNotNull null,
                    artist = o.str("singer").orEmpty(),
                    album = "",
                    coverUrl = null,
                    durationMs = parseDur(o.str("duration")),
                    extra = o.str("typeEname") ?: "yc",
                )
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val type = typeOf(song)
            val url = "http://mobileapi.5sing.kugou.com/song/getSongUrl".toHttpUrl().newBuilder()
                .addQueryParameter("songid", song.id)
                .addQueryParameter("songtype", type)
                .build()
            val root = runCatching { json.parseToJsonElement(get(url.toString())).jsonObject }.getOrNull()
                ?: return@withContext null
            if (root.str("code") != "1000") return@withContext null
            val data = root["data"]?.jsonObject ?: return@withContext null
            // 按请求档位挑：sq=320k、hq=中档、lq=低档
            val order = when (preferred.rank) {
                Quality.EXHIGH.rank, Quality.LOSSLESS.rank, Quality.HIRES.rank, Quality.JYMASTER.rank,
                Quality.DOLBY.rank -> listOf("squrl" to Quality.EXHIGH, "hqurl" to Quality.HIGH, "lqurl" to Quality.STANDARD)
                Quality.HIGH.rank -> listOf("hqurl" to Quality.HIGH, "squrl" to Quality.EXHIGH, "lqurl" to Quality.STANDARD)
                else -> listOf("lqurl" to Quality.STANDARD, "hqurl" to Quality.HIGH, "squrl" to Quality.EXHIGH)
            }
            for ((key, q) in order) {
                val u = data.str(key)?.takeIf { it.startsWith("http") } ?: continue
                return@withContext StreamInfo(
                    url = u,
                    quality = q,
                    sizeBytes = (data.str(key.replace("url", "size"))?.toLongOrNull() ?: 0L),
                    format = data.str(key.replace("url", "ext")) ?: "mp3",
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "https://5sing.kugou.com/",
                    ),
                )
            }
            null
        }

    override suspend fun lyric(song: Song): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "http://mobileapi.5sing.kugou.com/song/newget".toHttpUrl().newBuilder()
                .addQueryParameter("songid", song.id)
                .addQueryParameter("songtype", typeOf(song))
                .addQueryParameter("songfields", "")
                .addQueryParameter("userfields", "")
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            root["data"]?.jsonObject?.str("dynamicWords")
        }.getOrNull()
    }

    private fun parseDur(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        val parts = s.split(':')
        return when (parts.size) {
            3 -> (parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()) * 1000
            2 -> (parts[0].toLong() * 60 + parts[1].toLong()) * 1000
            else -> 0L
        }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
}
