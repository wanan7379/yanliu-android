package com.yanchi.music.data.source.xmfwav

import com.yanchi.music.core.log.YLog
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

/**
 * 小蜜蜂音乐网 xmfwav.com（0.13.26 接入）。
 *
 * 之前判它「不给流」是因为只看了搜索结果页 `/srcj/?kwd=`，那页只有热词标签。
 * 实测 2026-12-10 的真实结构：
 *  搜索  GET https://www.xmfwav.com/src/<关键词>
 *        → `<a href="/song/<数字id>" class="srcsong-item">`，里面
 *          `<span class="srcsong-name">歌名</span>-<span class="srcsinger-name">歌手</span>`，
 *          页头写着「共30首」。关键词查不到时页面退化成热词页，条数 0。
 *  详情  GET https://www.xmfwav.com/song/<id>
 *        → 页内 APlayer 初始化配置里直接写着直链：
 *          music: { title:'画沙', author:'周杰伦&袁咏琳', url:'https://gomplayer-online-public-service.163music-playerapi.sbs/... .ogg' }
 *        → 该域名实测 Range 返回 206 audio/ogg，能直接喂 Media3。
 *
 * 注意：站点是转码分发（.ogg，不是原站无损），所以这里只声明「标准/较高」两档，
 * 不给它挂无损标签骗人。
 */
class XmfwavSource : MusicSource {

    override val id = "xmfwav"
    override val displayName = "小蜜蜂"

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"

    private fun get(url: String, referer: String = "https://www.xmfwav.com/"): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Referer", referer)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            // 站点只有第一页（热搜度 TOP30），page 无效；翻页拿到的还是同一批，直接忽略
            val url = "https://www.xmfwav.com/src/".toHttpUrl().newBuilder()
                .addPathSegment(keyword)
                .build().toString()
            val html = runCatching { get(url) }.getOrElse {
                YLog.w(id, "搜索失败 $keyword: ${it.message}")
                return@withContext emptyList()
            }
            val re = Regex(
                """href="/song/(\d+)"\s+class="srcsong-item".*?""" +
                    """<span class="srcsong-name">(.+?)</span>.*?""" +
                    """<span class="srcsinger-name">(.+?)</span>""",
                RegexOption.DOT_MATCHES_ALL,
            )
            val songs = re.findAll(html).map { m ->
                val songId = m.groupValues[1]
                Song(
                    id = songId,
                    sourceId = id,
                    title = stripTags(m.groupValues[2]).trim(),
                    artist = stripTags(m.groupValues[3]).trim(),
                    album = "",
                    coverUrl = null,
                    durationMs = 0L,
                    // 详情页地址，取流时再解析出 .ogg 直链
                    extra = "/song/$songId",
                )
            }.filter { it.title.isNotBlank() }.take(size).toList()
            YLog.i(id, "搜索 $keyword -> ${songs.size} 条（页面 1 页）")
            songs
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val path = song.extra.ifBlank { "/song/${song.id}" }
            val html = runCatching { get("https://www.xmfwav.com$path") }.getOrElse {
                YLog.w(id, "详情页拉取失败 ${song.title}: ${it.message}")
                return@withContext null
            }
            val m = Regex("""url:\s*'([^']+)'""").find(html)
            val url = m?.groupValues?.get(1)?.replace("http://", "https://")
            if (url.isNullOrBlank() || !url.startsWith("http")) {
                YLog.w(id, "详情页里没解析到直链: ${song.title}")
                return@withContext null
            }
            YLog.i(id, "直链 ${song.title} -> ${url.take(90)}")
            StreamInfo(
                url = url,
                quality = Quality.HIGH,
                sizeBytes = 0L,
                format = if (url.endsWith(".ogg")) "ogg" else "mp3",
            )
        }

    override suspend fun lyric(song: Song): String? = null

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").trim()
}
