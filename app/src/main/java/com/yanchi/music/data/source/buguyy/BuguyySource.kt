package com.yanchi.music.data.source.buguyy

import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * buguyy.top（musicdl 里的 BuguyyMusicClient）——免登录聚合源。
 *
 * 搜索：GET /api/search?keyword=&page=1 → data[] { id, title, singer, picurl, about(带歌词正文) }
 * 取流：GET /api/geturl?id= → { url, name, lrc }，实测返回酷我 CDN mp3 直链。
 * 抖取的 id 是 base64，直接回传给 geturl 即可，不要解码。
 */
class BuguyySource : MusicSource {
    override val id = "buguyy"
    override val displayName = "buguyy"

    private val json = Json { ignoreUnknownKeys = true }
    private val lrcCache = ConcurrentHashMap<String, String>()
    private val durCache = ConcurrentHashMap<String, Long>()

    private val home = "https://buguyy.top/"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to home,
        "Accept" to "application/json, text/plain, */*",
    )

    private fun get(url: String): String {
        val req = Request.Builder().url(url).apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.EXHIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://buguyy.top/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            val items = root["data"]?.jsonArray ?: return@withContext emptyList()
            items.mapNotNull { el ->
                val o = el.jsonObject
                val rawId = o["id"]?.jsonPrimitive?.contentOrNull
                val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (rawId.isNullOrBlank() || title.isBlank()) return@mapNotNull null
                val songId = "buguyy:$rawId"
                // about 里常带整段歌词（<br/> 分隔），先存着，取流时若有正式 LRC 再覆盖
                o["about"]?.jsonPrimitive?.contentOrNull
                    ?.replace("<br/>", "\n")?.replace("&amp;", "&")
                    ?.takeIf { it.contains("[00:") }
                    ?.let { about ->
                        lrcCache.putIfAbsent(songId, about)
                        lastTimeMs(about)?.let { d -> durCache[songId] = d }
                    }
                Song(
                    id = songId,
                    sourceId = id,
                    title = title,
                    artist = o["singer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    album = "",
                    coverUrl = o["picurl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                    durationMs = durCache[songId] ?: 0L,
                    extra = rawId,
                )
            }.take(size)
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val url = "https://buguyy.top/api/geturl".toHttpUrl().newBuilder()
                .addQueryParameter("id", song.extra)
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            val streamUrl = root["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                ?: return@withContext null
            root["lrc"]?.jsonPrimitive?.contentOrNull?.takeIf { it.contains("[00:") }?.let {
                lrcCache[song.id] = it
                lastTimeMs(it)?.let { d -> durCache[song.id] = d }
            }
            StreamInfo(
                url = streamUrl,
                quality = if (streamUrl.contains(".flac")) Quality.LOSSLESS else Quality.EXHIGH,
                sizeBytes = 0L,
                format = if (streamUrl.contains(".flac")) "flac" else "mp3",
                headers = if (url.toString().contains("kuwo.cn")) mapOf("User-Agent" to Http.UA)
                else mapOf("User-Agent" to Http.UA, "Referer" to home),
            )
        }

    override suspend fun lyric(song: Song): String? =
        withContext(Dispatchers.IO) {
            lrcCache[song.id]?.takeIf { it.isNotBlank() } ?: run {
                resolveStream(song)
                lrcCache[song.id]
            }
        }

    override suspend fun enrichDuration(song: Song): Long? {
        durCache[song.id]?.let { return it }
        // 列表接口不带时长，拉一次解析拿 LRC，用末行时间戳当总时长
        val lrc = lrcCache[song.id] ?: runCatching { resolveStream(song); lrcCache[song.id] }.getOrNull()
        return lrc?.let { lastTimeMs(it) }?.also { durCache[song.id] = it }
    }

    private fun lastTimeMs(lrc: String): Long? {
        var last = -1L
        Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""").findAll(lrc).forEach { m ->
            val min = m.groupValues[1].toLongOrNull() ?: return@forEach
            val sec = m.groupValues[2].toLongOrNull() ?: return@forEach
            val frac = m.groupValues[3]
            val ms = if (frac.isBlank()) 0L else frac.padEnd(3, '0').take(3).toLong()
            last = maxOf(last, min * 60_000 + sec * 1000 + ms)
        }
        return last.takeIf { it > 0 }
    }
}
