package com.yanchi.music.data.source.xiageba

import com.yanchi.music.core.coroutines.io

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.quark.QuarkShareSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
 * 下个吧（xiageba.liumingye.cn）：少数直接给 JSON 的站，不用解析 HTML。
 *  搜索 GET https://xiageba.liumingye.cn/api/music/search?q=&page=&pageSize=
 *        （会 302 到 so.liumingye.cn，OkHttp 默认跟随，不用手写 -L）
 *  详情 GET https://so.liumingye.cn/api/music/{id}  → downloads[] 里挑 url 以 pan.quark.cn 开头的项
 * 实测 2026-12-09：「夜曲&周杰伦」首条 id=cmtdpyow10rstggvg8mjiwcgp，quality=["夸克MP3","夸克FLAC"]。
 * 注意 title 字段本身带「歌名&歌手」，artist 字段也单独给，拼展示名时别重复。
 */
class XiagebaSource : QuarkShareSource() {
    override val id = "xiageba"
    override val displayName = "下个吧"
    override val spec = SourceSpec(
        id = "xiageba",
        displayName = "下个吧",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "下个吧 源",
        musicdlClient = "XiagebaMusicClient",
        probeUrl = null,
        login = false,
    )


    private suspend fun getJson(url: String): String {
        val headers = mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "https://xiageba.liumingye.cn/",
            "Accept" to "application/json, text/plain, */*",
        )
        return Http.call(url, headers, raw = true) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.LOSSLESS, Quality.HIGH)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://xiageba.liumingye.cn/api/music/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("pageSize", "20")
                .build().toString()
            val body = Fails.guard { getJson(url) }
            val arr = runCatching { AppJson.parseToJsonElement(body).jsonObject["data"] as JsonArray }
                .getOrNull() ?: run {
                YLog.w(id, "返回结构不认识: ${body.take(120)}")
                return@io emptyList()
            }
            val out = arr.mapNotNull { it as? JsonObject }.map { o ->
                val sid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@map null
                val rawTitle = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                // 站点把「歌名&歌手」塞在 title 里，取 & 前那段作标题，干净些
                val title = rawTitle.substringBefore('&').ifBlank { rawTitle }
                val artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val album = o["album"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val cover = o["cover"]?.jsonPrimitive?.contentOrNull
                val qualities = (o["quality"] as? JsonArray)?.mapNotNull {
                    it.jsonPrimitive.contentOrNull
                }.orEmpty().joinToString(" / ")
                Song(
                    id = sid, sourceId = sid, title = title.trim(), artist = artist.trim(),
                    album = if (album.isBlank()) qualities else album, coverUrl = cover,
                    durationMs = 0L, extra = "",
                )
            }.filterNotNull()
            out.take(size)
        }

    override suspend fun shareUrl(song: Song): String? = io {
        val body = runCatching { getJson("https://so.liumingye.cn/api/music/${song.id}") }
            .getOrElse {
                YLog.w(id, "详情失败: ${it.message}")
                return@io null
            }
        val downloads = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["downloads"] as? JsonArray
        }.getOrNull() ?: run {
            YLog.w(id, "详情无 downloads: ${body.take(160)}")
            return@io null
        }
        val quark = downloads.mapNotNull { it as? JsonObject }
            .mapNotNull { it["url"]?.jsonPrimitive?.contentOrNull }
            .firstOrNull { it.startsWith("https://pan.quark.cn/") }
        if (quark.isNullOrBlank()) {
            YLog.w(id, "downloads 里没有夸克项: ${song.title}")
            return@io null
        }
        YLog.i(id, "取到分享 $quark")
        quark
    }
}
