package com.yanchi.music.data.source.bodian

import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * 波点（musicdl 的 BodianMusicClient，接口在酷我旗下 bd-api.kuwo.cn）。
 *
 * 实测（2026-12-09）：
 *  - 搜索 200，返回 id/name/artist/album/duration/albumPic
 *  - checkRight 200，data.audition.car_url 是 128k 全曲直链
 *  - audioUrl（320k/flac）返回 code:-1 Service error —— 该曲没有 freeSign，要走会员
 *
 * 签名：sign = md5("kuwotest" + 参数里所有字母数字按字典序拼接 + [md5(body+"kuwotest")] + path)
 * 纯 md5，不需要账号。
 */
class BodianSource : MusicSource {
    override val id = "bodian"
    override val displayName = "波点"

    private val json = Json { ignoreUnknownKeys = true }
    private val deviceId: String = md5hex(UUID.randomUUID().toString())

    private fun appHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Dart/3.3 (dart:io)",
        "plat" to "win",
        "api-ver" to "application/json",
        "channel" to "W1",
        "brand" to "Windows 11 Pro for Workstations",
        "net" to "wifi",
        "content-type" to "application/json",
        "ver" to "1.1.5",
        "svrver" to "13",
        "devid" to deviceId,
        "qimei36" to deviceId,
    )

    private fun get(url: String): String {
        val req = Request.Builder().url(url).apply {
            appHeaders().forEach { (k, v) -> header(k, v) }
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "$BASE/api/search/music/list".toHttpUrl().newBuilder()
                .addQueryParameter("pn", page.toString())
                .addQueryParameter("rn", size.toString())
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("correct", "1")
                .addQueryParameter("uid", "-1")
                .addQueryParameter("token", "")
                .build()
            val root = json.parseToJsonElement(get(url.toString())).jsonObject
            val list = root["data"]?.jsonObject?.get("resultList")?.jsonArray ?: return@withContext emptyList()
            list.mapNotNull { el ->
                val o = el.jsonObject
                val sid = o.str("id") ?: return@mapNotNull null
                val title = o.str("name") ?: o.str("songName") ?: return@mapNotNull null
                Song(
                    id = sid,
                    sourceId = id,
                    title = title,
                    artist = o.str("artist").orEmpty(),
                    album = o.str("album").orEmpty(),
                    coverUrl = o.str("albumPic") ?: o.str("albumPic120"),
                    durationMs = (o["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000,
                    extra = o.str("freeSign").orEmpty(),
                )
            }
        }

    /**
     * 只走 checkRight 的 audition 分支（128k 全曲）。高档位在没登录时必然 code:-1，
     * 所以这里不假装能拿到——返回的实际档位是 STANDARD，界面会照实显示降级。
     */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val musicId = song.id
            val freeSign = song.extra
            val params = linkedMapOf(
                "uid" to "-1",
                "token" to "",
                "timestamp" to System.currentTimeMillis().toString(),
                "musicId" to musicId,
                "freeSign" to freeSign,
            )
            params["sign"] = sign("/api/play/music/v2/checkRight", params, "")
            val body = """{"musicId":$musicId,"freeSign":"$freeSign"}"""
            val url = "$BASE/api/play/music/v2/checkRight?".plus(params.entries.joinToString("&") { "${it.key}=${it.value}" })
            val req = Request.Builder().url(url).apply {
                appHeaders().forEach { (k, v) -> header(k, v) }
                post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            }.build()
            val text = try {
                Http.rawClient.newCall(req).execute().use { it.body?.string().orEmpty() }
            } catch (e: IOException) {
                throw e
            }
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return@withContext null
            val data = root["data"]?.jsonObject ?: return@withContext null
            val audition = data["audition"]?.jsonObject ?: return@withContext null
            val url0 = audition.str("car_url") ?: audition.str("url") ?: return@withContext null
            if (!url0.startsWith("http")) return@withContext null
            StreamInfo(
                url = url0,
                quality = Quality.STANDARD,
                sizeBytes = 0L,
                format = audition.str("format") ?: "mp3",
                headers = mapOf("User-Agent" to "Dart/3.3 (dart:io)", "Referer" to "https://bodian.kuwo.cn/"),
            )
        }

    override suspend fun lyric(song: Song): String? = null

    /** 源码里的签名：md5("kuwotest" + 参数中字母数字排序 + path) */
    private fun sign(path: String, params: Map<String, String>, body: String): String {
        val query = params.entries.joinToString("&") { "${it.key}=${it.value}" }
        var seed = "kuwotest" + query.filter { it.isLetterOrDigit() }.toList().sorted().joinToString("")
        if (body.isNotEmpty()) seed += md5hex(body + "kuwotest")
        return md5hex(seed + path)
    }

    private fun md5hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        private const val BASE = "https://bd-api.kuwo.cn"
    }
}
