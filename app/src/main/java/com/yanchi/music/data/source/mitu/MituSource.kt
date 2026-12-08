package com.yanchi.music.data.source.mitu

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
 * qqmp3.vip（musicdl 里的 MituMusicClient）——免登录聚合源。
 *
 * 搜索：GET /api/songs.php?keyword=&type=search → data[] { rid, name, artist, pic }
 * 取流：GET /api/kw.php?rid=&type=json&level=exhigh&lrc=true → data { url, size:"4.12 MB", lrc }
 * 实测：返回酷我 CDN 的 mp3 直链（Range 请求 206），并发返回 50 条结果，带完整 LRC 与体积。
 * 搜索列表本身不带时长，时长从 LRC 末行时间戳反推（[enrichDuration] + 取流时顺手算）。
 */
class MituSource : MusicSource {
    override val id = "mitu"
    override val displayName = "QQMP3"

    private val json = Json { ignoreUnknownKeys = true }
    private val lrcCache = ConcurrentHashMap<String, String>()
    private val durCache = ConcurrentHashMap<String, Long>()

    private val baseReferer = "https://www.qqmp3.vip/"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to baseReferer,
        "Origin" to "https://www.qqmp3.vip",
        "Accept" to "application/json, text/plain, */*",
    )

    private fun get(url: String): String {
        val req = Request.Builder().url(url).apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://api.qqmp3.vip/api/songs.php".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("type", "search")
                .build()
            val body = get(url.toString())
            val root = json.parseToJsonElement(body).jsonObject
            val items = root["data"]?.jsonArray ?: return@withContext emptyList()
            items.mapNotNull { el ->
                val o = el.jsonObject
                val rid = o["rid"]?.jsonPrimitive?.contentOrNull
                val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (rid.isNullOrBlank() || name.isBlank()) null else Song(
                    id = "mitu:$rid",
                    sourceId = id,
                    title = name,
                    artist = o["artist"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    album = "",
                    coverUrl = o["pic"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                    durationMs = durCache["mitu:$rid"] ?: 0L,
                    extra = rid,
                )
            }.take(size)
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val rid = song.extra
            // level 按用户选的档位走；拿不到就往下降，别固定写死 exhigh
            val levels = when (preferred) {
                Quality.JYMASTER, Quality.HIRES -> listOf("lossless", "exhigh", "hq", "standard")
                Quality.LOSSLESS -> listOf("lossless", "exhigh", "hq", "standard")
                Quality.DOLBY, Quality.EXHIGH -> listOf("exhigh", "hq", "standard")
                Quality.HIGH -> listOf("hq", "standard")
                Quality.STANDARD -> listOf("standard")
            }
            var data: kotlinx.serialization.json.JsonObject? = null
            var hitLevel = "standard"
            for (lv in levels) {
                val url = "https://api.qqmp3.vip/api/kw.php".toHttpUrl().newBuilder()
                    .addQueryParameter("rid", rid)
                    .addQueryParameter("type", "json")
                    .addQueryParameter("level", lv)
                    .addQueryParameter("lrc", "true")
                    .build()
                val root = runCatching {
                    json.parseToJsonElement(get(url.toString())).jsonObject
                }.getOrNull() ?: continue
                val d = root["data"]?.jsonObject ?: continue
                if (d["url"]?.jsonPrimitive?.contentOrNull?.startsWith("http") == true) {
                    data = d; hitLevel = lv; break
                }
            }
            data ?: return@withContext null
            val streamUrl = data["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                ?: return@withContext null
            data["lrc"]?.jsonPrimitive?.contentOrNull?.let { lrc ->
                if (lrc.isNotBlank()) {
                    lrcCache[song.id] = lrc
                    lastTimeMs(lrc)?.let { durCache[song.id] = it }
                }
            }
            StreamInfo(
                url = streamUrl,
                // 报实际命中的档位，别一律写 exhigh：否则面板永远显示 exhigh，
                // 用户切到「标准」也看不出变化
                quality = when {
                    streamUrl.contains(".flac") || hitLevel == "lossless" -> Quality.LOSSLESS
                    hitLevel == "exhigh" -> Quality.EXHIGH
                    hitLevel == "hq" -> Quality.HIGH
                    else -> Quality.STANDARD
                },
                sizeBytes = parseHumanSize(data["size"]?.jsonPrimitive?.contentOrNull),
                format = if (streamUrl.contains(".flac")) "flac" else "mp3",
                headers = if (streamUrl.contains("kuwo.cn")) mapOf("User-Agent" to Http.UA)
                else mapOf("User-Agent" to Http.UA, "Referer" to baseReferer),
            )
        }

    override suspend fun lyric(song: Song): String? =
        withContext(Dispatchers.IO) {
            lrcCache[song.id]?.takeIf { it.isNotBlank() } ?: run {
                // 用户直接开播前点歌词时，单独拉一次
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

    private fun parseHumanSize(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val num = text.trim().substringBefore(' ').toDoubleOrNull() ?: return 0L
        val unit = text.trim().substringAfter(' ', "").uppercase()
        val factor = when {
            unit.startsWith("GB") || unit.startsWith("G") -> 1024L * 1024 * 1024
            unit.startsWith("MB") || unit.startsWith("M") -> 1024L * 1024
            unit.startsWith("KB") || unit.startsWith("K") -> 1024L
            else -> 1L
        }
        return (num * factor).toLong()
    }

    /** 从 LRC 里取最后一个有效时间戳（秒级/百分秒级都认） */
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
