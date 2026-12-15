package com.yanchi.music.data.source.audius

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * Audius 免登录源（musicdl 里的 AudiusMusicClient）。
 *
 * 搜索：GET https://api.audius.co/v1/tracks/search?query=&app_name=  → data[] { id, title, duration(秒), user.name, artwork }
 * 取流：GET https://api.audius.co/v1/tracks/{id}/stream?app_name=  → 302 到 CDN，返回 audio/mpeg
 * 实测：搜索 10 条、直链 200 / audio-mpeg / 8.9MB 可播。曲库偏欧美独立音乐，中文歌少。
 */
class AudiusSource : HttpSource() {
    override val id = "audius"
    override val displayName = "Audius"
    override val spec = SourceSpec(
        id = "audius",
        displayName = "Audius",
        group = SourceSpec.GROUP_PLATFORM,
        note = "海外站，免登录搜索 + 直链",
        musicdlClient = "AudiusMusicClient",
        probeUrl = "https://audius.co",
        login = true,
    )

    private val appName = "musicdl"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to "https://audius.co/",
        "Accept" to "application/json",
    )

    private suspend fun get(url: String): String = text(url, headers(), raw = true)

    override fun supportedQualities(): List<Quality> = listOf(Quality.EXHIGH)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://api.audius.co/v1/tracks/search".toHttpUrl().newBuilder()
                .addQueryParameter("query", keyword)
                .addQueryParameter("app_name", appName)
                .addQueryParameter("limit", size.toString())
                .addQueryParameter("offset", (page * size).toString())
                .build()
            val root = AppJson.parseToJsonElement(get(url.toString())).jsonObject
            val items = root["data"]?.jsonArray ?: return@io emptyList()
            items.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull
                val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isNullOrBlank() || title.isBlank()) return@mapNotNull null
                val artwork = o["artwork"]?.jsonObject
                Song(
                    id = "audius:$id",
                    sourceId = this@AudiusSource.id,
                    title = title,
                    artist = o["user"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    album = o["album_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    coverUrl = (artwork?.get("480x480") ?: artwork?.get("150x150"))
                        ?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                    durationMs = (o["duration"]?.jsonPrimitive?.longOrNull ?: o["duration"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L) * 1000L,
                    extra = id,
                )
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            val url = "https://api.audius.co/v1/tracks/${song.extra}/stream".toHttpUrl().newBuilder()
                .addQueryParameter("app_name", appName)
                .build()
            StreamInfo(
                url = url.toString(),
                quality = Quality.EXHIGH,
                sizeBytes = 0L,
                format = "mp3",
                headers = mapOf("User-Agent" to Http.UA, "Referer" to "https://audius.co/"),
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
