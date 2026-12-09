package com.yanchi.music.data.source.kugou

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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * 酷狗音乐（musicdl 里的 KugouMusicClient）。
 *
 * 原仓库走的是 web 端 comm 签名 + 风控，实测 `wwwapi.kugou.com/yy/index.php?r=play/getdata`
 * 一律 `err_code=30020`。换移动站那条老接口就通了（2026-12-09 实测）：
 *  搜索  GET https://songsearch.kugou.com/song_search_v2?keyword=&page=&pagesize=
 *        → data.lists[]：SongName / SingerName / AlbumName / FileHash(HQFileHash/SQFileHash)
 *                         / Duration(秒) / AlbumImage / Privilege
 *  取流  GET https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=
 *        → url（sharefs.kugou.com 动态直链，Range 206 audio/mpeg）
 *        付费曲这一层不给 url，只回 `"error": "需要付费"`、privilege=10，按此如实报不可播
 *  歌词  GET https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=&duration=&hash=
 *        → candidates[].id/accesskey → /download?fmt=lrc
 *
 * 音质：FileHash=128k、HQFileHash=320k、SQFileHash=无损，三档哈希不同，各自单独取流。
 */
class KugouSource : MusicSource {
    override val id = "kugou"
    override val displayName = "酷狗音乐"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun get(url: String, referer: String = "https://www.kugou.com/"): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", referer)
            .build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.LOSSLESS, Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://songsearch.kugou.com/song_search_v2".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("pagesize", size.coerceIn(1, 30).toString())
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            if (root["status"]?.jsonPrimitive?.intOrNull != 1) return@withContext emptyList()
            val lists = root["data"]?.jsonObject?.get("lists")?.jsonArray ?: return@withContext emptyList()
            lists.mapNotNull { el ->
                val o = el.jsonObject
                val name = o.str("SongName")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val hash = o.str("FileHash")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val extra = JsonObject(
                    mapOf(
                        "hash" to lit(hash),
                        "hq" to lit(o.str("HQFileHash").orEmpty()),
                        "sq" to lit(o.str("SQFileHash").orEmpty()),
                        "albumImage" to lit(o.str("AlbumImage").orEmpty()),
                        "hashPrivilege" to lit((o["Privilege"]?.jsonPrimitive?.intOrNull ?: 0).toString()),
                    )
                )
                Song(
                    id = "kugou:$hash",
                    sourceId = id,
                    title = stripTags(name),
                    artist = cleanSinger(o.str("SingerName").orEmpty()),
                    album = o.str("AlbumName").orEmpty(),
                    coverUrl = o.str("AlbumImage")?.takeIf { it.startsWith("http") },
                    durationMs = (o["Duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                    extra = extra.toString(),
                )
            }
        }

    /** 「晴天（Live）」这类后缀留着用户能分得清版本，只去掉 HTML 高亮标签 */
    private fun stripTags(raw: String): String =
        raw.replace(Regex("<[^>]+>"), "").trim()

    /** 酷狗多歌手是「A、B」连写，换成标准分隔，界面更好认 */
    private fun cleanSinger(raw: String): String =
        raw.replace("、", " / ").trim().ifBlank { "未知歌手" }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val extra = runCatching { json.parseToJsonElement(song.extra).jsonObject }.getOrNull()
            val candidates = buildList {
                val sq = extra?.str("sq").orEmpty()
                val hq = extra?.str("hq").orEmpty()
                val h = extra?.str("hash").orEmpty().ifBlank { song.id.removePrefix("kugou:") }
                // 默认档从高到低，但只试这个源真正有哈希的档
                if (sq.isNotBlank()) add(sq to Quality.LOSSLESS)
                if (hq.isNotBlank()) add(hq to Quality.EXHIGH)
                if (h.isNotBlank()) add(h to Quality.STANDARD)
            }
            if (candidates.isEmpty()) return@withContext null

            // fallbackChain 里下标越小档越高，升序排就是「先试无损、再 320、最后 128」
            // requested 只影响提示文案，不参与排序：酷狗的哈希档位是站点定的，不是用户能选的
            val sorted = candidates.sortedBy { Quality.fallbackChain.indexOf(it.second) }

            var lastError: String? = null
            for ((hash, quality) in sorted) {
                val url = "https://m.kugou.com/app/i/getSongInfo.php".toHttpUrl().newBuilder()
                    .addQueryParameter("cmd", "playInfo")
                    .addQueryParameter("hash", hash)
                    .build()
                val root = runCatching { json.parseToJsonElement(get(url.toString(), "https://m.kugou.com/")).jsonObject }
                    .getOrElse {
                        lastError = "接口异常 ${it.message}"
                        return@withContext null
                    }
                val link = root.str("url").orEmpty()
                if (!link.startsWith("http")) {
                    lastError = root.str("error")?.takeIf { it.isNotBlank() } ?: "该曲目没有直链"
                    continue
                }
                val actual = root["bitRate"]?.jsonPrimitive?.intOrNull ?: 0
                // 返回的码率低到 128 就别硬冒充无损：按真实码率报档
                val realQuality = when {
                    actual >= 900_000 || quality == Quality.LOSSLESS && root.str("extName") == "flac" -> Quality.LOSSLESS
                    actual >= 300_000 -> Quality.EXHIGH
                    actual >= 190_000 -> Quality.HIGH
                    else -> quality
                }
                return@withContext StreamInfo(
                    url = link,
                    quality = realQuality,
                    sizeBytes = root["fileSize"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
                        ?: root["fileSize"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L,
                    format = root.str("extName").orEmpty().ifBlank { "mp3" },
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "https://www.kugou.com/",
                    ),
                )
            }
            if (lastError != null) com.yanchi.music.core.log.YLog.w("kugou", "${song.title} 取流失败: $lastError")
            null
        }

    override suspend fun lyric(song: Song): String? = withContext(Dispatchers.IO) {
        runCatching {
            val hash = runCatching { json.parseToJsonElement(song.extra).jsonObject.str("hash") }
                .getOrNull().orEmpty().ifBlank { song.id.removePrefix("kugou:") }
            val searchUrl = "https://lyrics.kugou.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("ver", "1")
                .addQueryParameter("man", "yes")
                .addQueryParameter("client", "pc")
                .addQueryParameter("keyword", "${song.artist} - ${song.title}")
                .addQueryParameter("duration", song.durationMs.toString())
                .addQueryParameter("hash", hash)
                .build()
            val root = json.parseToJsonElement(get(searchUrl.toString(), "https://www.kugou.com/")).jsonObject
            val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@runCatching null
            val lid = cand.str("id") ?: return@runCatching null
            val key = cand.str("accesskey") ?: return@runCatching null
            val dl = "https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
                .addQueryParameter("ver", "1")
                .addQueryParameter("client", "pc")
                .addQueryParameter("id", lid)
                .addQueryParameter("accesskey", key)
                .addQueryParameter("fmt", "lrc")
                .addQueryParameter("charset", "utf8")
                .build()
            val body = json.parseToJsonElement(get(dl.toString(), "https://www.kugou.com/")).jsonObject
            val b64 = body.str("content") ?: return@runCatching null
            val text = String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), Charsets.UTF_8)
            text.takeIf { it.contains("[0") }
        }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun lit(value: String) = kotlinx.serialization.json.JsonPrimitive(value)
}
