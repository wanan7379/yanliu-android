package com.yanchi.music.data.source.qianqian

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 千千音乐（musicdl 的 QianqianMusicClient，接口是太合的 music.91q.com）。
 *
 * 实测（2026-12-09）：
 *  搜索 sign = md5(参数串 + secret)，secret/APPID 是源码里硬编码的常量
 *  搜索 200（errno 22000 表示成功），data.typeTrack[] 有 title/TSID/duration/pic
 *  取流 /v1/song/tracklink?TSID&appid&rate&sign → data.path
 *      《少年》拿到了真实直链 audio04.dmhmusic.com；《成都》《时间都去哪儿了》path 为 null
 *      —— 有没有直链取决于该曲在太合有没有授权，所以逐档试、逐曲判断，不预判。
 */
class QianqianSource : HttpSource() {
    override val id = "qianqian"
    override val displayName = "千千音乐"
    override val spec = SourceSpec(
        id = "qianqian",
        displayName = "千千音乐",
        group = SourceSpec.GROUP_PLATFORM,
        note = "千千音乐 源",
        musicdlClient = "QianqianMusicClient",
        probeUrl = "https://music.taihe.com",
        login = true,
    )


    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to "https://music.91q.com/player",
        "Accept" to "*/*",
    )

    /** 手写请求已收口到 HttpSource.text（raw = 自己的客户端与 UA） */
    private suspend fun get(url: String): String = text(url, headers(), raw = true)

    private fun signed(params: MutableMap<String, String>): String {
        params["timestamp"] = (System.currentTimeMillis() / 1000).toString()
        val string = params.keys.sorted().joinToString("&") { "$it=${params[it]}" }
        params["sign"] = md5hex(string + SECRET)
        return params.keys.sorted().joinToString("&") { "$it=${params[it]}" }
    }

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val params = mutableMapOf(
                "word" to keyword,
                "type" to "1",
                "pageNo" to (page + 1).toString(),
                "pageSize" to size.toString(),
                "appid" to APPID,
            )
            val qs = signed(params)
            val url = "https://music.91q.com/v1/search?$qs"
            val root = AppJson.parseToJsonElement(get(url)).jsonObject
            val tracks = root["data"]?.jsonObject?.get("typeTrack")?.jsonArray ?: return@io emptyList()
            tracks.mapNotNull { el ->
                val o = el.jsonObject
                val tsid = o.str("TSID") ?: o.str("id") ?: return@mapNotNull null
                val title = o.str("title") ?: return@mapNotNull null
                val artistName = o["artist"]?.jsonArray
                    ?.mapNotNull { it.jsonObject.str("name") }
                    ?.joinToString("、")
                    .orEmpty()
                Song(
                    id = tsid,
                    sourceId = id,
                    title = title,
                    artist = artistName,
                    album = o.str("albumTitle").orEmpty(),
                    coverUrl = o.str("pic"),
                    durationMs = (o["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000,
                )
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            // rate: 3/2 是较高/高码，1 是标准；逐档试，拿到 path 就停
            val rates = when (preferred.rank) {
                Quality.EXHIGH.rank, Quality.LOSSLESS.rank, Quality.HIRES.rank,
                Quality.JYMASTER.rank, Quality.DOLBY.rank -> listOf("3" to Quality.EXHIGH, "2" to Quality.HIGH, "1" to Quality.STANDARD)
                Quality.HIGH.rank -> listOf("2" to Quality.HIGH, "1" to Quality.STANDARD, "3" to Quality.EXHIGH)
                else -> listOf("1" to Quality.STANDARD, "2" to Quality.HIGH, "3" to Quality.EXHIGH)
            }
            for ((rate, q) in rates) {
                val params = mutableMapOf(
                    "TSID" to song.id,
                    "appid" to APPID,
                    "rate" to rate,
                )
                val qs = signed(params)
                val text = runCatching { get("https://music.91q.com/v1/song/tracklink?$qs") }.getOrNull() ?: continue
                val data = runCatching {
                    AppJson.parseToJsonElement(text).jsonObject["data"]?.jsonObject
                }.getOrNull() ?: continue
                val path = data.str("path")?.takeIf { it.startsWith("http") } ?: continue
                return@io StreamInfo(
                    url = path,
                    quality = q,
                    sizeBytes = 0L,
                    format = if (path.contains(".flac")) "flac" else "mp3",
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "https://music.91q.com/",
                    ),
                )
            }
            null
        }

    override suspend fun lyric(song: Song): String? = null

    private fun md5hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        /** 源码 sources/qianqian.py 里写死的两个常量 */
        const val APPID = "16073360"
        const val SECRET = "0b50b02fd0d73a9c4c8c3a781c30845f"
    }
}
