package com.yanchi.music.data.source.gequsic

import com.yanchi.music.core.coroutines.io

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.quark.QuarkShareSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Base64
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.source.SourceSpec

/**
 * 歌曲客 / 歌曲海 两站共用一套模板：同一个 CMS，差异只有域名和详情路径。
 *  歌曲客 https://www.gequke.com/search?s=&page=  ，详情 /song/{id}
 *  歌曲海 https://www.gequhai.com/s/{kw}?page=   ，详情 /play/{id}
 *
 * 详情页把夸克链接藏在一个 base64 字段里，先做字符替换再解码：
 *   window.mp3_extra_url = 'a#R0c#M6Ly9wYW4ucXVhcmsuY24vcy9mZmYxMWUxZTNiOGY='
 *   → '#' 还原成 'H'、'%' 还原成 'S' → base64 解码 → https://pan.quark.cn/s/fff11e1e3b8f
 * 实测 2026-12-09：两站 /song/326 与 /play/326 都是《晴天》周杰伦 → 同一个分享链接。
 */
open class GeQuSource(
    override val id: String,
    override val displayName: String,
    private val host: String,
    private val searchPath: (String, Int, Boolean) -> String,
    private val detailPath: (String) -> String,
    /** 对照 musicdl 清单用的类名，让「未接入清单」能自动认出这两个子类 */
    private val musicdlClient: String? = null,
) : QuarkShareSource() {

    override val spec get() = SourceSpec(
        id = id,
        displayName = displayName,
        group = SourceSpec.GROUP_AGGREGATE,
        note = "HTML 站点，列表与详情都要解析页面",
        musicdlClient = musicdlClient,
    )

    /** 继承 QuarkShareSource（不继承 HttpSource），仍用自己的 okhttp 客户端，归 B9 的 C 档 */
    private fun get(url: String): String {
        val headers = mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "$host/",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "zh-CN,zh;q=0.9",
        )
        Http.newCall(url, headers, raw = true).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.LOSSLESS, Quality.HIGH)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = searchPath(keyword, page + 1, page > 0)
            val html = Fails.guard { get(url) }
            parseList(html).take(size)
        }

    /** 表格布局：第 1 列序号、第 2 列标题链到详情、第 3 列歌手 */
    private fun parseList(html: String): List<Song> {
        val out = mutableListOf<Song>()
        val rowRe = Regex("<tr>?.*?</tr>", setOf(RegexOption.DOT_MATCHES_ALL))
        for (row in rowRe.findAll(html)) {
            val tds = Regex("<td.*?>.*?</td>", setOf(RegexOption.DOT_MATCHES_ALL)).findAll(row.value)
                .map { it.value }.toList()
            if (tds.size < 3) continue
            val href = Regex("href=\"([^\"]+)\"").find(tds.getOrNull(1) ?: "")
                ?.groupValues?.get(1) ?: continue
            val songId = Regex("/(?:song|play)/([0-9A-Za-z]+)").find(href)?.groupValues?.get(1) ?: continue
            val title = Regex("<a[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
                .find(tds[1])?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")
                ?.replace("&amp;", "&")?.trim() ?: continue
            val artist = tds[2].replace(Regex("<[^>]+>"), "").replace("&amp;", "&").trim()
            out += Song(
                id = songId, sourceId = songId, title = title, artist = artist,
                album = "", coverUrl = null, durationMs = 0L, extra = href,
            )
        }
        if (out.isEmpty()) YLog.w(id, "没解析到条目")
        return out
    }

    override suspend fun shareUrl(song: Song): String? = io {
        val linked = song.extra.ifBlank { detailPath(song.id) }
        val html = runCatching { get("$host$linked") }.getOrElse {
            YLog.w(id, "详情失败: ${it.message}")
            return@io null
        }
        val raw = Regex("window\\.mp3_extra_url = '([^']*)'").find(html)?.groupValues?.get(1)
        if (raw.isNullOrBlank()) {
            YLog.w(id, "详情页没有 mp3_extra_url: ${song.title}")
            return@io null
        }
        val decoded = runCatching {
            String(Base64.getDecoder().decode(raw.replace('#', 'H').replace('%', 'S')), Charsets.UTF_8)
        }.getOrNull()
        if (decoded.isNullOrBlank()) {
            YLog.w(id, "解密失败: $raw")
            return@io null
        }
        YLog.i(id, "取出分享 $decoded")
        decoded
    }
}

/** 歌曲客：搜索入口 /search?s=，详情 /song/{id} */
class GequkeSource : GeQuSource(
    id = "gequke",
    displayName = "歌曲客",
    host = "https://www.gequke.com",
    searchPath = { kw, page, more ->
        val u = "https://www.gequke.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("s", kw).addQueryParameter("page", page.toString()).build()
        u.toString()
    },
    detailPath = { "/song/$it" },
    musicdlClient = "GequkeMusicClient",
)

/** 歌曲海：搜索入口 /s/{kw}，详情 /play/{id}（中文关键词必须编码好） */
class GequhaiSource : GeQuSource(
    id = "gequhai",
    displayName = "歌曲海",
    host = "https://www.gequhai.com",
    searchPath = { kw, page, more ->
        val u = ("https://www.gequhai.com/s/" + java.net.URLEncoder.encode(kw, "UTF-8")).toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString()).build()
        u.toString()
    },
    detailPath = { "/play/$it" },
    musicdlClient = "GequhaiMusicClient",
)
