package com.yanchi.music.data.source.leedodo

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * music.leedodo.com（musicdl 里的 LeedodoMusicClient）—— WordPress 轻音乐库。
 *
 * 搜索：GET /wp-json/wp/v2/posts?search=&per_page=  → 每条 { id, title.rendered, link: /song/{id}/ }
 *       实测 200，返回 post 列表；站点主张"钢琴/轻音乐"，中文流行歌命中率一般。
 * 取流：GET /req/mp3/{id}/ → 302 后 Content-Type audio/mpeg，支持 Range。
 * 列表不带歌手与时长，artist 留空，播放页里有"艺术家"分类但不额外请求。
 */
class LeedodoSource : HttpSource() {
    override val id = "leedodo"
    override val displayName = "乐多多"
    override val spec = SourceSpec(
        id = "leedodo",
        displayName = "乐多多",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "乐多多 源",
        musicdlClient = "LeedodoMusicClient",
        probeUrl = null,
        login = false,
    )

    private val base = "https://music.leedodo.com"

    private suspend fun get(url: String): String =
        text(url, mapOf("User-Agent" to Http.UA, "Referer" to "$base/", "Accept" to "application/json"), raw = true)

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val whole = searchOnce(keyword, page, size)
            if (whole.isEmpty() && keyword.contains(' ')) searchOnce(keyword.substringBefore(' '), page, size) else whole
        }

    private suspend fun searchOnce(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "$base/wp-json/wp/v2/posts".toHttpUrl().newBuilder()
                .addQueryParameter("search", keyword)
                .addQueryParameter("per_page", size.coerceIn(1, 20).toString())
                .addQueryParameter("page", (page + 1).toString())
                .build()
            val body = Fails.guard { get(url.toString()) }
            val arr = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body).jsonArray }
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
        io {
            val streamUrl = "$base/req/mp3/${song.extra}/"
            // 先探一次，404 就当不可用，避免播放器拿到空流
            val ok = runCatching {
                fetch(streamUrl, mapOf("User-Agent" to Http.UA, "Referer" to "$base/"), raw = true).ok
            }.getOrDefault(false)
            if (!ok) return@io null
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
