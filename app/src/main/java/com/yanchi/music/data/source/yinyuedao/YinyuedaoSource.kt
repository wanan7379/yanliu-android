package com.yanchi.music.data.source.yinyuedao

import android.util.Base64
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * 音乐岛 1mp3.top（对应 musicdl 的 YinyuedaoMusicClient）——免登录。
 *
 * 搜索：GET /search.html?keyword=<kw>，结果行是 a[href^=/mdetail/] 里 `div.row` 至少两列
 *      （第一列歌名、第二列歌手），href 末段是 base64 token（解出来是 "<music_id>|<日期>"）
 * 详情：GET /mdetail/<token>，歌词在 section#demo article 文本里，封面 #album-cover
 * 取流：GET /geturl?id=<token>&quality=exhigh&type=json → data.url（酷我 CDN）
 * 实测：晴天 首条 → 206 audio/mpeg，data.quality="高音质 MP3"。
 */
class YinyuedaoSource : MusicSource {
    override val id = "yinyuedao"
    override val displayName = "音乐岛"

    private val json = Json { ignoreUnknownKeys = true }
    private val lrcCache = ConcurrentHashMap<String, String>()
    private val home = "https://1mp3.top/"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to home,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9",
    )

    private fun get(url: String, extra: Map<String, String> = emptyMap()): String {
        val req = Request.Builder().url(url).apply {
            headers().forEach { (k, v) -> header(k, v) }
            extra.forEach { (k, v) -> header(k, v) }
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://1mp3.top/search.html?keyword=" + URLEncoder.encode(keyword, "UTF-8")
            val doc = Jsoup.parse(get(url))
            doc.select("a[href^=/mdetail/]").mapNotNull { a ->
                val cols = a.select("div.row > div")
                if (cols.size < 2) return@mapNotNull null
                val token = a.attr("href").substringAfterLast('/')
                if (token.isBlank()) return@mapNotNull null
                val title = cols[0].text().trim()
                if (title.isBlank()) return@mapNotNull null
                Song(
                    id = "yinyuedao:$token",
                    sourceId = this@YinyuedaoSource.id,
                    title = title,
                    artist = cols[1].text().trim(),
                    album = "",
                    coverUrl = null,
                    durationMs = 0L,
                    extra = token,
                )
            }.take(size)
        }

    private data class Detail(val lyric: String?, val cover: String?, val durationMs: Long)

    /** token 里是 base64("<id>|<yyyymmdd>")，App 解码只为展示，取流仍用 token */
    private fun decodeToken(token: String): String = runCatching {
        String(Base64.decode(token, Base64.DEFAULT)).substringBefore('|')
    }.getOrDefault(token)

    private fun fetchDetail(token: String): Detail {
        val html = get("https://1mp3.top/mdetail/$token")
        val doc = Jsoup.parse(html)
        val lyric = doc.selectFirst("section#demo article")
            ?.text()?.trim()
            ?.replace(Regex("\n+"), "\n")
            ?.takeIf { it.contains("[") }
        val cover = doc.selectFirst("#album-cover")?.attr("src")
            ?: doc.selectFirst(".cover-art img")?.attr("src")
        // 没给时长，从歌词最后一行时间戳推（musicdl 也是这么做的）
        val duration = lyric?.lineSequence()?.lastOrNull()?.let { last ->
            Regex("""\[\s*(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""").find(last)?.let { m ->
                val min = m.groupValues[1].toLongOrNull() ?: 0
                val sec = m.groupValues[2].toLongOrNull() ?: 0
                val frac = m.groupValues[3]
                val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0
                min * 60_000 + sec * 1000 + ms
            }
        } ?: 0L
        return Detail(lyric, cover?.takeIf { it.startsWith("http") || it.startsWith("/") }, duration)
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val body = get(
                "https://1mp3.top/geturl?id=${song.extra}&quality=exhigh&type=json",
                mapOf(
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Referer" to "https://1mp3.top/mdetail/${song.extra}",
                ),
            )
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return@withContext null
            val streamUrl = root["data"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("http") } ?: return@withContext null
            // 取流返回里的歌词顺手缓存
            root["data"]?.jsonObject?.get("lrc")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.contains("[00:") }?.let { lrcCache[song.id] = it }
            StreamInfo(
                url = streamUrl,
                quality = Quality.STANDARD,
                sizeBytes = 0L,
                format = if (streamUrl.contains(".flac")) "flac" else "mp3",
                // 酷我 CDN 带 Referer 会 403
                headers = mapOf("User-Agent" to Http.UA),
            )
        }

    override suspend fun lyric(song: Song): String? =
        withContext(Dispatchers.IO) {
            lrcCache[song.id] ?: runCatching { fetchDetail(song.extra).lyric }.getOrNull()
                ?.also { lrcCache[song.id] = it }
        }

    override suspend fun enrichDuration(song: Song): Long? =
        withContext(Dispatchers.IO) {
            runCatching { fetchDetail(song.extra).durationMs }.getOrNull()?.takeIf { it > 0 }
        }

    /** 调试用：把 token 解出来的原始 id 打印出来核对 */
    fun debugId(song: Song): String = decodeToken(song.extra)
}
