package com.yanchi.music.data.source.itunes

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * iTunes Search API，匿名可用、无需 key。
 *
 * 搜索：GET https://itunes.apple.com/search?term=&media=music&entity=song&limit=&offset=
 * 直链：results[].previewUrl —— 注意这是苹果给的 **30 秒试听**，不是完整曲目。
 * 所以本源的 duration 故意写成预览长度、界面标「试用」，不拿完整时长骗进度条。
 */
class ITunesSource : HttpSource() {
    override val id = "itunes"
    override val displayName = "iTunes"
    override val spec = SourceSpec(
        id = "itunes",
        displayName = "iTunes",
        group = SourceSpec.GROUP_OTHER,
        note = "海外站，免登录搜索 + 试听直链",
        musicdlClient = "ITunesMusicClient",
        probeUrl = "https://itunes.apple.com",
        login = true,
    )


    private suspend fun get(url: String): String = text(url, raw = true)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = io {
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", keyword)
            .addQueryParameter("media", "music")
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", size.toString())
            .addQueryParameter("offset", (page * size).toString())
            .build()
        val body = Fails.guard { get(url.toString()) }
        val results = Fails.guard(FailKind.Schema) {
            AppJson.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: throw Fails.schema("$id: results 缺失")
        }
        results.mapNotNull { el ->
            val o = el.jsonObject
            val trackId = o["trackId"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val title = o["trackName"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val preview = o["previewUrl"]?.jsonPrimitive?.contentOrNull
            if (preview.isNullOrBlank()) return@mapNotNull null
            Song(
                id = trackId.toString(),
                sourceId = id,
                title = title,
                artist = o["artistName"]?.jsonPrimitive?.contentOrNull ?: "未知歌手",
                album = o["collectionName"]?.jsonPrimitive?.contentOrNull ?: "",
                coverUrl = o["artworkUrl100"]?.jsonPrimitive?.contentOrNull?.replace("100x100", "600x600"),
                // 只有 30 秒试听，时长就照实写 30 秒
                durationMs = 30_000L,
                extra = preview,
            )
        }
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? {
        val url = song.extra.takeIf { it.startsWith("http") } ?: return null
        return StreamInfo(url = url, quality = Quality.STANDARD, sizeBytes = 0L, format = "30 秒试听")
    }

    override suspend fun lyric(song: Song): String? = null

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)
}
