package com.yanchi.music.data.source.leedodo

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

/**
 * music.leedodo.com（musicdl 里的 LeedodoMusicClient）—— WordPress 轻音乐库。
 *
 * 搜索：GET /wp-json/wp/v2/posts?search=&per_page=  → 每条 { id, title.rendered, link: /song/{id}/ }
 *       实测 200，返回 post 列表；站点主张"钢琴/轻音乐"，中文流行歌命中率一般。
 * 取流：GET /req/mp3/{id}/ → 302 后 Content-Type audio/mpeg，支持 Range。
 * 列表不带歌手与时长，artist 留空，播放页里有"艺术家"分类但不额外请求。
 */
class LeedodoSource : MusicSource {
    override val id = "leedodo"
    override val displayName = "乐多多"

    private val base = "https://music.leedodo.com"
    private val json = Json { ignoreUnknownKeys = true }

    private fun get(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", "$base/")
            .header("Accept", "application/json")
            .build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val whole = searchOnce(keyword, page, size)
            if (whole.isEmpty() && keyword.contains(' ')) searchOnce(keyword.substringBefore(' '), page, size) else whole
        }

    private suspend fun searchOnce(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "$base/wp-json/wp/v2/posts".toHttpUrl().newBuilder()
                .addQueryParameter("search", keyword)
                .addQueryParameter("per_page", size.coerceIn(1, 20).toString())
                .addQueryParameter("page", (page + 1).toString())
                .build()
            val arr = runCatching { json.parseToJsonElement(get(url.toString())).jsonArray }.getOrNull()
                ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val postId = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val title = o["title"]?.jsonObject?.get("rendered")?.jsonPrimitive?.contentOrNull
                    ?.replace(Regex("<[^>]+>"), "")
                    ?.replace("&amp;", "&")?.replace("&#8217;", "'")?.replace("&quot;", "\"")
                    ?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Song(
                    id = "leedodo:$postId",
                    sourceId = id,
                    title = title,
                    artist = "",
                    album = "",
                    coverUrl = null,
                    durationMs = 0L,
                    extra = postId,
                )
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val streamUrl = "$base/req/mp3/${song.extra}/"
            // 先探一次，404 就当不可用，避免播放器拿到空流
            val ok = runCatching {
                val req = Request.Builder().url(streamUrl).header("User-Agent", Http.UA).header("Referer", "$base/").build()
                Http.rawClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (!ok) return@withContext null
            StreamInfo(
                url = streamUrl,
                quality = Quality.STANDARD,
                sizeBytes = 0L,
                format = "mp3",
                headers = mapOf("User-Agent" to Http.UA, "Referer" to "$base/"),
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
