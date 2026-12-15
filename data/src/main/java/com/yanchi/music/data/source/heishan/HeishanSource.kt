package com.yanchi.music.data.source.heishan

import com.yanchi.music.core.coroutines.io

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.quark.CollectionTag
import com.yanchi.music.core.quark.QuarkShareSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.source.SourceSpec

/**
 * 黑山（163cn.cc）：和 kkws 同一个「搜索 → 详情页 → 夸克分享」形状，但页面结构不同。
 *  搜索 GET /search.html?keyword=&page=  → .songslist ul li / a[href^="/songs/"]
 *  取流 GET /download/{id}.html?t=0（FLAC）与 ?t=1（MP3），页面里直接是 pan.quark.cn 分享链接
 * 实测 2026-12-09：搜索解析到 20 条；/download/125412.html?t=0 给出 pan.quark.cn/s/8de9cd4175af。
 */
class HeishanSource : QuarkShareSource() {
    override val id = "heishan"
    override val displayName = "黑山"
    override val spec = SourceSpec(
        id = "heishan",
        displayName = "黑山",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "黑山 源",
        musicdlClient = "HeishanMusicClient",
        probeUrl = null,
        login = false,
    )

    /** 继承 QuarkShareSource（不继承 HttpSource），仍用自己的 okhttp 客户端，归 B9 的 C 档 */
    private fun get(url: String): String {
        val headers = mapOf("User-Agent" to Http.UA, "Referer" to "https://www.163cn.cc/")
        Http.newCall(url, headers, raw = true).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.LOSSLESS, Quality.HIGH)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://www.163cn.cc/search.html".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .build()
            val html = Fails.guard { get(url.toString()) }
            parseList(html).take(size)
        }

    private fun parseList(html: String): List<Song> {
        val out = mutableListOf<Song>()
        val liRe = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.DOT_MATCHES_ALL))
        for (m in liRe.findAll(html)) {
            val b = m.groupValues[1]
            val id = Regex("/songs/(\\d+)\\.html").find(b)?.groupValues?.get(1) ?: continue
            val title = Regex("<h3>(.*?)</h3>", RegexOption.DOT_MATCHES_ALL).find(b)
                ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()
                ?.replace("&amp;", "&") ?: continue
            val singer = Regex("<div class=\"s\">(.*?)</div>", RegexOption.DOT_MATCHES_ALL).find(b)
                ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
            val cover = Regex("<img src=\"([^\"]+)\"").find(b)?.groupValues?.get(1)
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            val formats = Regex("<span>(.*?)</span>", RegexOption.DOT_MATCHES_ALL).findAll(b)
                .map { it.groupValues[1].trim() }.filter { it.matches(Regex("[A-Za-z0-9/]+")) }.toList()
            out += Song(
                id = id, sourceId = id, title = title, artist = singer,
                album = CollectionTag.decorate(title, formats.joinToString(" / ")), coverUrl = cover, durationMs = 0L,
            )
        }
        if (out.isEmpty()) YLog.w("heishan", "没解析到条目")
        return out
    }

    override suspend fun shareUrl(song: Song): String? = io {
        for (t in listOf(0, 1)) {
            val html = runCatching { get("https://www.163cn.cc/download/${song.id}.html?t=$t") }
                .getOrElse { continue }
            val quark = Regex("https://pan\\.quark\\.cn/s/[A-Za-z0-9_-]+").find(html)?.value
            if (!quark.isNullOrBlank()) {
                YLog.i("heishan", "t=$t 取到分享 $quark")
                return@io quark
            }
        }
        YLog.w("heishan", "没拿到夸克分享: ${song.title}")
        null
    }
}
