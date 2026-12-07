package com.yanchi.music.data.source.fangpi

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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 放屁网 fangpiw.com（对应 musicdl 的 FangpiMusicClient）——免登录。
 *
 * 搜索：GET /s/<keyword> 是一页 HTML，结果行是 div.row 里的 a[href^=/music/]
 * 详情：GET /music/<id>，正文里 `window.appData = JSON.parse('…')`（\u0022 转义的 JSON），
 *      含 play_id / mp3_title / mp3_author / mp3_cover / mp3_duration / 歌词 div#content-lrc
 * 取流：POST /member/common-play-url，表单 id=play_id&purpose=play → data.url
 * 实测：拿到酷我 CDN 的 mp3 直链，Range 请求 206，时长 04:29 与列表一致。
 */
class FangpiSource : MusicSource {
    override val id = "fangpi"
    override val displayName = "放屁网"

    private val json = Json { ignoreUnknownKeys = true }
    private val lrcCache = ConcurrentHashMap<String, String>()

    private val home = "https://www.fangpiw.com/"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to home,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    )

    private fun get(url: String): String {
        val req = Request.Builder().url(url).apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    private fun postForm(url: String, form: Map<String, String>): String {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(url).apply {
            headers().forEach { (k, v) -> header(k, v) }
            header("Accept", "application/json, text/javascript, */*; q=0.01")
        }.post(body).build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://www.fangpiw.com".toHttpUrl().newBuilder()
                .addPathSegment("s")
                .addPathSegment(keyword)
                .build()
            val doc = Jsoup.parse(get(url.toString()))

            // 结果卡片：文本含「搜索结果」且有 h1.mark 的那个 div.card
            val card = doc.select("div.card").firstOrNull {
                it.text().contains("搜索结果") && it.selectFirst("h1.mark") != null
            } ?: return@withContext emptyList()

            card.select("div.row").mapNotNull { row ->
                val detail = row.selectFirst("a[href^=/music/][title]") ?: return@mapNotNull null
                if (row.selectFirst("a.btn[href^=/music/]") == null) return@mapNotNull null
                val id = detail.attr("href").substringAfterLast('/')
                val title = (row.selectFirst("span.text-primary")?.text() ?: detail.attr("title")).trim()
                if (id.isBlank() || title.isBlank()) return@mapNotNull null
                Song(
                    id = "fangpi:$id",
                    sourceId = this@FangpiSource.id,
                    title = title,
                    artist = row.selectFirst("small.text-jade")?.text()?.trim().orEmpty(),
                    album = "",
                    coverUrl = null,
                    durationMs = 0L,
                    extra = id,
                )
            }.take(size)
        }

    /** 详情页里的 appData：play_id 是加密串，取流必须用它 */
    private data class Detail(
        val playId: String,
        val title: String,
        val author: String,
        val cover: String?,
        val durationMs: Long,
        val lyric: String?,
    )

    private fun detailUrl(id: String) =
        "https://www.fangpiw.com".toHttpUrl().newBuilder().addPathSegment("music").addPathSegment(id).build().toString()

    private fun fetchDetail(id: String): Detail? {
        val html = get(detailUrl(id))
        val raw = Regex("""window\.appData\s*=\s*JSON\.parse\('([^']*)'\)""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return null

        // \u0022 是引号、\/ 是斜杠，其余 \uXXXX 交给 JSON 解析器
        val fixed = raw.replace("\\u0022", "\"")
        val obj = runCatching { json.parseToJsonElement(fixed).jsonObject }.getOrNull() ?: return null
        val playId = obj["play_id"]?.jsonPrimitive?.contentOrNull ?: return null

        // 歌词在 div#content-lrc
        val doc = Jsoup.parse(html)
        // 放屁网有的页面用 content-lrc，有的用 content-lrc2，两处都试
        val lyric = (doc.getElementById("content-lrc") ?: doc.getElementById("content-lrc2"))
            ?.text()?.replace("\\n", "\n")

        return Detail(
            playId = playId,
            title = obj["mp3_title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            author = obj["mp3_author"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            cover = obj["mp3_cover"]?.jsonPrimitive?.contentOrNull?.replace("\\/", "/")?.takeIf { it.startsWith("http") },
            durationMs = parseClock(obj["mp3_duration"]?.jsonPrimitive?.contentOrNull),
            lyric = lyric?.takeIf { it.contains("[00:") },
        )
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val detail = fetchDetail(song.extra) ?: return@withContext null
            detail.lyric?.let { lrcCache[song.id] = it }
            val respBody = postForm(
                "https://www.fangpiw.com/member/common-play-url",
                mapOf("id" to detail.playId, "purpose" to "play"),
            )
            val root = runCatching { json.parseToJsonElement(respBody).jsonObject }.getOrNull()
                ?: return@withContext null
            val streamUrl = root["data"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("http") } ?: return@withContext null
            StreamInfo(
                url = streamUrl,
                quality = Quality.STANDARD,
                sizeBytes = 0L,
                format = if (streamUrl.contains(".flac")) "flac" else "mp3",
                // 酷我CDN(kw-lv.kuwo.cn)带 Referer 会直接 403，只留 UA
                headers = mapOf("User-Agent" to Http.UA),
            )
        }

    override suspend fun lyric(song: Song): String? =
        withContext(Dispatchers.IO) {
            lrcCache[song.id] ?: runCatching { fetchDetail(song.extra)?.lyric }.getOrNull()
                ?.also { lrcCache[song.id] = it }
        }

    override suspend fun enrichDuration(song: Song): Long? =
        withContext(Dispatchers.IO) {
            runCatching { fetchDetail(song.extra)?.durationMs }.getOrNull()?.takeIf { it > 0 }
        }

    private fun parseClock(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().split(':').mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600_000 + parts[1] * 60_000 + parts[2] * 1000
            2 -> parts[0] * 60_000 + parts[1] * 1000
            else -> 0L
        }
    }
}
