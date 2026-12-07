package com.yanchi.music.data.source.kuwo

import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.security.MessageDigest
import kotlin.random.Random

/**
 * 酷我音乐（走波点/酷我 App 的接口，musicdl 的 BodianMusicClient 同源）。
 * 搜索 bd-api.kuwo.cn，直链 mobi.kuwo.cn 的 convert_url_with_sign，匿名可用，
 * 实测能拿到 flac。曲库对华语流行覆盖明显好于咪咕。
 */
class KuwoSource : MusicSource {
    override val id = "kuwo"
    override val displayName = "酷我"

    private val json = Json { ignoreUnknownKeys = true }

    /** 设备号只生成一次，保持会话一致 */
    private val deviceId: String by lazy {
        val uuid = java.util.UUID.randomUUID().toString()
        MessageDigest.getInstance("MD5").digest(uuid.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    override fun supportedQualities(): List<Quality> = Quality.fallbackChain

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://bd-api.kuwo.cn/api/search/music/list".toHttpUrl().newBuilder()
                .addQueryParameter("pn", page.toString())
                .addQueryParameter("rn", size.toString())
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("correct", "1")
                .addQueryParameter("uid", "-1")
                .addQueryParameter("token", "")
                .build()

            val req = Request.Builder().url(url).get().apply {
                header("user-agent", "Dart/3.3 (dart:io)")
                header("plat", "win")
                header("api-ver", "application/json")
                header("channel", "W1")
                header("brand", "Windows 11 Pro for Workstations")
                header("net", "wifi")
                header("content-type", "application/json")
                header("ver", "1.1.5")
                header("svrver", "13")
                header("devid", deviceId)
                header("qimei36", deviceId)
            }.build()

            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val root = runCatching { json.parseToJsonElement(resp.body.string()).jsonObject }.getOrNull()
                    ?: return@withContext emptyList()
                val list = root["data"]?.jsonObject?.get("resultList")?.jsonArray
                    ?: return@withContext emptyList()

                list.mapNotNull { el ->
                    val o = el.jsonObject
                    val rid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = o["name"]?.jsonPrimitive?.contentOrNull
                        ?: o["songName"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    Song(
                        id = rid,
                        sourceId = id,
                        title = title,
                        artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        album = o["album"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        coverUrl = o["albumPic"]?.jsonPrimitive?.contentOrNull
                            ?: o["albumPic120"]?.jsonPrimitive?.contentOrNull,
                        durationMs = (o["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                    )
                }
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val chain = when (preferred.rank) {
                Quality.LOSSLESS.rank, Quality.HIRES.rank, Quality.JYMASTER.rank ->
                    listOf("2000kflac", "320kmp3", "128kmp3")
                Quality.EXHIGH.rank, Quality.DOLBY.rank -> listOf("320kmp3", "128kmp3")
                else -> listOf("128kmp3")
            }

            for (br in chain) {
                val url = "https://mobi.kuwo.cn/mobi.s".toHttpUrl().newBuilder()
                    .addQueryParameter("f", "web")
                    .addQueryParameter("user", Random.nextInt(1_000_000, 10_000_000).toString())
                    .addQueryParameter("source", "kwplayerhd_ar_4.3.0.8_tianbao_T1A_qirui.apk")
                    .addQueryParameter("type", "convert_url_with_sign")
                    .addQueryParameter("br", br)
                    .addQueryParameter("rid", song.id)
                    .build()

                val req = Request.Builder().url(url).get().apply {
                    header("User-Agent", "Dart/2.19 (dart:io)")
                    header("plat", "ar")
                    header("channel", "aliopen")
                }.build()

                val data = runCatching {
                    Http.rawClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        json.parseToJsonElement(resp.body.string()).jsonObject["data"]?.jsonObject
                    }
                }.getOrNull() ?: continue

                val streamUrl = data["url"]?.jsonPrimitive?.contentOrNull
                if (streamUrl.isNullOrBlank()) continue

                return@withContext StreamInfo(
                    url = streamUrl,
                    quality = when {
                        br.endsWith("flac") -> Quality.LOSSLESS
                        br.startsWith("320") -> Quality.EXHIGH
                        else -> Quality.STANDARD
                    },
                    sizeBytes = 0L,
                    format = if (br.endsWith("flac")) "flac" else "mp3",
                )
            }
            null
        }

    /** 酷我歌词接口未接入，先返回 null 由 UI 决定是否展示 */
    override suspend fun lyric(song: Song): String? = null
}
