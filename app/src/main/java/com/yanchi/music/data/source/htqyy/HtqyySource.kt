package com.yanchi.music.data.source.htqyy

import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * htqyy.com（musicdl 里的 HTQYYMusicClient）—— 好听音乐网。
 *
 * 搜索：GET http://www.htqyy.com/home/search?wd=  → 页面 ul#musicList 里每个 li.musicItem
 *       一条：<span class="title"><a href="/play/267" title="青花瓷" sid="267">…
 * 取流：GET /play/{sid} → 播放页脚本里 fileHost + "var mp3"
 *       实测拼出 http://s1.htqyy.com/play9/267/mp3/1，Content-Type audio/mpeg、支持 Range。
 * 无时长、无正式歌词，封面取播放页 imgUrl。
 */
class HtqyySource : MusicSource {
    override val id = "htqyy"
    override val displayName = "好听音乐"

    private val base = "http://www.htqyy.com"
    private val coverCache = ConcurrentHashMap<String, String>()

    private fun get(url: String, referer: String = "$base/"): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", referer)
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val whole = searchOnce(keyword, size)
            // 站内是整串匹配：「周杰伦 晴天」一条都搜不到，「周杰伦」却有 10 条，所以空结果时退回首词
            if (whole.isEmpty() && keyword.contains(' ')) searchOnce(keyword.substringBefore(' '), size) else whole
        }

    private suspend fun searchOnce(keyword: String, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "$base/home/search".toHttpUrl().newBuilder()
                .addQueryParameter("wd", keyword)
                .build()
            val html = get(url.toString())
            val out = ArrayList<Song>()
            var blockStart = html.indexOf("class=\"musicItem\"")
            while (blockStart >= 0 && out.size < size) {
                val blockEnd = html.indexOf("</li>", blockStart).let { if (it < 0) html.length else it }
                val block = html.substring(maxOf(0, blockStart - 40), blockEnd)
                blockStart = html.indexOf("class=\"musicItem\"", blockEnd)

                val sid = Regex("""sid="(\d+)"""").find(block)?.groupValues?.get(1)
                val title = Regex("""class="title"><a[^>]*?title="([^"]*)"""").find(block)?.groupValues?.get(1)
                    ?.trim()?.takeIf { it.isNotBlank() }
                if (sid == null || title == null) continue
                val artist = Regex("""class="artistName"><a[^>]*>([^<]*)<""").find(block)?.groupValues?.get(1)?.trim().orEmpty()
                val album = Regex("""class="albumName"><a[^>]*>([^<]*)<""").find(block)?.groupValues?.get(1)?.trim().orEmpty()
                out += Song(
                    id = "htqyy:$sid",
                    sourceId = id,
                    title = title,
                    artist = artist,
                    album = album,
                    coverUrl = coverCache["htqyy:$sid"],
                    durationMs = 0L,
                    extra = sid,
                )
            }
            out
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val html = runCatching { get("$base/play/${song.extra}") }.getOrNull() ?: return@withContext null
            val fileHost = Regex("""fileHost\s*=\s*"([^"]*)"""").find(html)?.groupValues?.get(1)
            val mp3Path = Regex("""var\s+mp3\s*=\s*"([^"]*)"""").find(html)?.groupValues?.get(1)
            if (fileHost.isNullOrBlank() || mp3Path.isNullOrBlank()) return@withContext null
            Regex("""imgUrl\s*=\s*"([^"]*)"""").find(html)?.groupValues?.get(1)
                ?.takeIf { it.startsWith("http") }
                ?.let { coverCache[song.id] = it }
            val streamUrl = fileHost + mp3Path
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
