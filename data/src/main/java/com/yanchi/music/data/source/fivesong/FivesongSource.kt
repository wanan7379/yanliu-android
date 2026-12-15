package com.yanchi.music.data.source.fivesong

import com.yanchi.music.core.coroutines.io

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.network.MemoryCookieJar
import com.yanchi.music.core.quark.CollectionTag
import com.yanchi.music.core.quark.QuarkShareSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 5song（5song.xyz）：搜索 → 详情 → POST 下载接口拿夸克分享链接。
 *
 * 三个实测坑（2026-12-09）：
 *  1) 根路径 `/` 返回 000，只有 `/index.html` 和 `/search.html` 正常；详情页必须带 Referer 才 200。
 *  2) 下载接口 POST /play/songdown.php 必须带「详情页给的会话 Cookie」（secure_guest_token / visitor），
 *     裸 POST 一律 403 {"code":403,"msg":"非正常请求"} —— 所以这里给源单独配一个内存 Cookie 罐。
 *  3) 搜索结果很多是「合集包」（如《太阳之子》合集），一个分享里含多首；转存后取包内最大文件播一首。
 * 实测：/gangtai/22656.html → data-t=0 得 pan.quark.cn/s/7898ec6cb195、t=1 得 …8a4d9214f710。
 */
class FivesongSource : QuarkShareSource() {
    override val id = "fivesong_quark"
    override val displayName = "5song"
    override val spec = SourceSpec(
        id = "fivesong_quark",
        displayName = "5song",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "网盘分享站：搜索能出，取流要夸克 Cookie",
        musicdlClient = "FiveSongMusicClient",
        probeUrl = null,
        login = false,
    )


    /** 每个实例一条会话，保证「详情页 → 下载接口」的 Cookie 连续 */
    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(MemoryCookieJar())
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val base = "https://www.5song.xyz"

    private fun get(path: String): String {
        // client 保留：它带 MemoryCookieJar，要保证「详情页 → 下载接口」的会话连续。
        // 只是不再自己搭 builder —— 走 Http.newCallWith。
        val headers = mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "$base/index.html",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "zh-CN,zh;q=0.9",
        )
        Http.newCallWith(client, if (path.startsWith("http")) path else base + path, headers).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.LOSSLESS, Quality.HIGH)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "$base/search.html".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .build().toString()
            val html = Fails.guard { get(url) }
            parseList(html).take(size)
        }

    private fun parseList(html: String): List<Song> {
        val out = mutableListOf<Song>()
        val liRe = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.DOT_MATCHES_ALL))
        for (m in liRe.findAll(html)) {
            val b = m.groupValues[1]
            val href = Regex("<a href=\"(/[^\"]+)\"").find(b)?.groupValues?.get(1) ?: continue
            if (!href.matches(Regex("/\\w+/\\d+\\.html"))) continue
            val songId = Regex("(\\d+)\\.html").find(href)?.groupValues?.get(1) ?: continue
            val title = Regex("<h3>(.*?)</h3>", RegexOption.DOT_MATCHES_ALL).find(b)
                ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.replace("&amp;", "&")?.trim()
                ?: continue
            val singer = Regex("<div class=\"singer\">(.*?)</div>", RegexOption.DOT_MATCHES_ALL)
                .find(b)?.groupValues?.get(1)?.trim().orEmpty()
            val cover = Regex("<img src=\"([^\"]+)\"").find(b)?.groupValues?.get(1)
            val formats = Regex("<span>\\s*(FLAC|MP3|APE|WAV)\\s*</span>", RegexOption.IGNORE_CASE)
                .findAll(b).map { it.groupValues[1].uppercase() }.toList()
            out += Song(
                id = songId, sourceId = songId, title = title, artist = singer,
                album = CollectionTag.decorate(title, formats.joinToString(" / ")), coverUrl = cover, durationMs = 0L,
                extra = href,
            )
        }
        if (out.isEmpty()) YLog.w(id, "没解析到条目")
        return out
    }

    override suspend fun shareUrl(song: Song): String? = io {
        val detail = song.extra.ifBlank { "/index.html" }
        // 先访问详情页：这一步拿到 secure_guest_token / visitor
        val html = runCatching { get(detail) }.getOrElse {
            YLog.w(id, "详情失败（重试一次）: ${it.message}")
            runCatching { get(detail) }.getOrElse {
                YLog.w(id, "详情仍失败: ${it.message}")
                return@io null
            }
        }
        val channels = Regex("<li class=\"mobileDown\" data-t=\"([^\"]*)\"").findAll(html)
            .map { it.groupValues[1] }.toList()
        YLog.i(id, "详情 ${song.id} 可用通道 $channels")
        for (t in channels.ifEmpty { listOf("0", "1") }) {
            val body = """{"id":"${song.id}","terminal":"pc","t":"$t","visitor":""}"""
                .toRequestBody("application/json;charset=UTF-8".toMediaType())
            val headers = mapOf(
                "User-Agent" to Http.UA,
                "Referer" to if (detail.startsWith("http")) detail else base + detail,
                "Origin" to base,
                "X-Requested-With" to "XMLHttpRequest",
                "Accept" to "application/json, text/plain, */*",
            )
            val text = runCatching {
                Http.newCallWith(client, "$base/play/songdown.php", headers, body = body).execute().use { it.body.string() }
            }.getOrElse { continue }
            val url = runCatching {
                AppJson.parseToJsonElement(text).jsonObject["url"]?.jsonPrimitive?.content
            }.getOrNull()
            if (!url.isNullOrBlank() && url.contains("quark.cn")) {
                YLog.i(id, "t=$t 取到分享 $url")
                return@io url
            }
            YLog.w(id, "t=$t 返回不可用: ${text.take(120)}")
        }
        null
    }
}
