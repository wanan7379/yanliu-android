package com.yanchi.music.data.source.kuwo

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.network.Http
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
import java.security.MessageDigest
import kotlin.random.Random
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 酷我音乐（走波点/酷我 App 的接口，musicdl 的 BodianMusicClient 同源）。
 * 搜索 bd-api.kuwo.cn，直链 mobi.kuwo.cn 的 convert_url_with_sign，匿名可用，
 * 实测能拿到 flac。曲库对华语流行覆盖明显好于咪咕。
 */
class KuwoSource : HttpSource() {
    override val id = "kuwo"
    override val displayName = "酷我"
    override val spec = SourceSpec(
        id = "kuwo",
        displayName = "酷我",
        group = SourceSpec.GROUP_PLATFORM,
        note = "酷我 源",
        musicdlClient = "KuwoMusicClient",
        probeUrl = "https://www.kuwo.cn",
        login = true,
    )


    /** 设备号只生成一次，保持会话一致 */
    private val deviceId: String by lazy {
        val uuid = java.util.UUID.randomUUID().toString()
        MessageDigest.getInstance("MD5").digest(uuid.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    override fun supportedQualities(): List<Quality> = Quality.fallbackChain

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://bd-api.kuwo.cn/api/search/music/list".toHttpUrl().newBuilder()
                .addQueryParameter("pn", page.toString())
                .addQueryParameter("rn", size.toString())
                .addQueryParameter("keyword", keyword)
                .addQueryParameter("correct", "1")
                .addQueryParameter("uid", "-1")
                .addQueryParameter("token", "")
                .build()

            val kwHeaders = mapOf(
                "user-agent" to "Dart/3.3 (dart:io)",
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
            val r = fetch(url.toString(), kwHeaders, raw = true)
            if (!r.ok) throw Fails.http("kuwo", r.code)
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(r.body).jsonObject }
            val list = root["data"]?.jsonObject?.get("resultList")?.jsonArray
                ?: return@io emptyList()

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

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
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

                val data = runCatching {
                    val r = fetch(
                        url.toString(),
                        mapOf("User-Agent" to "Dart/2.19 (dart:io)", "plat" to "ar", "channel" to "aliopen"),
                        raw = true,
                    )
                    if (!r.ok) return@runCatching null
                    AppJson.parseToJsonElement(r.body).jsonObject["data"]?.jsonObject
                }.getOrNull() ?: continue

                val streamUrl = data["url"]?.jsonPrimitive?.contentOrNull
                if (streamUrl.isNullOrBlank()) continue

                return@io StreamInfo(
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
