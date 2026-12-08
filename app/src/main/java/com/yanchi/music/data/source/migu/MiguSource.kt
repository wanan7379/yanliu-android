package com.yanchi.music.data.source.migu

import com.yanchi.music.core.crypto.MiguCrypto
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

/**
 * 咪咕音乐官方接口（musicdl 的 MiguMusicClient）。
 * 搜索走 c.musicapp.migu.cn 的 search_all.do，直链走 strategy/listen-url/h5/v2.4。
 * 匿名态给的是 MP3 128k/320k，取到什么就标什么，不冒充无损。
 */
class MiguSource : MusicSource {
    override val id = "migu"
    override val displayName = "咪咕"

    private val json = Json { ignoreUnknownKeys = true }

    private fun headers() = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Origin" to "https://h5.nf.migu.cn",
        "Referer" to "https://h5.nf.migu.cn/",
        "ua" to "Android_migu",
        "version" to "6.8.8",
        "channel" to "014021I",
        "subchannel" to "014021I",
    )

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://c.musicapp.migu.cn/v1.0/content/search_all.do".toHttpUrl().newBuilder()
                .addQueryParameter("text", keyword)
                .addQueryParameter("pageNo", (page + 1).toString())
                .addQueryParameter("pageSize", size.toString())
                .addQueryParameter("isCopyright", "1")
                .addQueryParameter("sort", "1")
                .addQueryParameter("searchSwitch", SEARCH_SWITCH)
                .build()

            val req = Request.Builder().url(url).get().apply {
                headers().forEach { (k, v) -> header(k, v) }
            }.build()

            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = MiguCrypto.decode(resp.body.bytes(), resp.header("signature"))
                val root = runCatching { json.parseToJsonElement(String(body, Charsets.UTF_8)).jsonObject }
                    .getOrNull() ?: return@withContext emptyList()
                val list = root["songResultData"]?.jsonObject?.get("result")?.jsonArray
                    ?: return@withContext emptyList()

                list.mapNotNull { el ->
                    val o = el.jsonObject
                    val contentId = o["contentId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val copyrightId = o["copyrightId"]?.jsonPrimitive?.contentOrNull ?: ""
                    val covers = o["imgItems"]?.jsonArray
                    val cover = covers?.lastOrNull()?.jsonObject?.get("img")?.jsonPrimitive?.contentOrNull
                        ?: o["img3"]?.jsonPrimitive?.contentOrNull
                        ?: o["img1"]?.jsonPrimitive?.contentOrNull
                    val singers = o["singers"]?.jsonArray
                        ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                        ?.filter { it.isNotBlank() }
                        ?.joinToString(", ")
                        .orEmpty()
                    val album = o["albums"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()

                    // 搜索结果里直接给 lyricUrl，先存下来；直链接口偶尔不给它
                    o["lyricUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?.let { lrcUrls[contentId] = it }

                    Song(
                        id = contentId,
                        sourceId = id,
                        title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artist = singers,
                        album = album,
                        coverUrl = cover,
                        durationMs = 0L,     // 咪咕搜索结果里没有时长，播放后由播放器补
                        extra = copyrightId,
                    )
                }
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val lrcUrl = arrayOfNulls<String>(1)
            requestStream(song.id, song.extra, preferred, lrcUrl)?.also {
                val url = lrcUrl[0]
                if (!url.isNullOrBlank()) lrcUrls[song.id] = url
            }
        }

    /** 歌词地址按曲目 id 存。用单一字段会让上一首的歌词串到下一首 */
    private val lrcUrls = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun requestStream(
        contentId: String,
        copyrightId: String,
        preferred: Quality,
        lrcUrlHolder: Array<String?>,
    ): StreamInfo? {
        // 按用户选的档位决定先试哪一级，不能永远从最高档开始试：
        // 否则选了「标准」也照样拿回无损流，切换音质看起来完全没反应
        val order = when (preferred) {
            Quality.JYMASTER, Quality.HIRES -> listOf("ZQ", "SQ", "HQ", "PQ", "LQ")
            Quality.LOSSLESS -> listOf("SQ", "HQ", "PQ", "LQ")
            Quality.DOLBY, Quality.EXHIGH -> listOf("HQ", "PQ", "LQ")
            Quality.HIGH -> listOf("PQ", "LQ")
            Quality.STANDARD -> listOf("LQ")
        }
        for ((flag, resourceType) in FORMATS.filter { it.first in order }.sortedBy { order.indexOf(it.first) }) {
            val url = "https://c.musicapp.migu.cn/strategy/listen-url/h5/v2.4".toHttpUrl().newBuilder()
                .addQueryParameter("contentId", contentId)
                .addQueryParameter("copyrightId", copyrightId)
                .addQueryParameter("resourceType", resourceType)
                .addQueryParameter("netType", "01")
                .addQueryParameter("toneFlag", flag)
                .addQueryParameter("scene", "")
                .addQueryParameter("lowerQualityContentId", contentId)
                .build()

            val req = Request.Builder().url(url).get().apply {
                headers().forEach { (k, v) -> header(k, v) }
                header("Content-Type", "application/json;charset=UTF-8")
                header("birth", "h5page")
                header("signature", "1")
            }.build()

            val result = runCatching {
                Http.rawClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = MiguCrypto.decode(resp.body.bytes(), resp.header("signature"))
                    json.parseToJsonElement(String(body, Charsets.UTF_8)).jsonObject["data"]?.jsonObject
                }
            }.getOrNull() ?: continue

            val streamUrl = result["url"]?.jsonPrimitive?.contentOrNull
            if (streamUrl.isNullOrBlank()) continue

            lrcUrlHolder[0] = result["lrcUrl"]?.jsonPrimitive?.contentOrNull
                ?: result["song"]?.jsonObject?.get("lrcUrl")?.jsonPrimitive?.contentOrNull

            return StreamInfo(
                url = streamUrl,
                quality = qualityOf(streamUrl, flag),
                sizeBytes = 0L,
                format = if (streamUrl.contains(".flac")) "flac" else "mp3",
            )
        }
        return null
    }

    /** 不按请求的档位硬标，按真实 URL 里的码率标记说话 */
    private fun qualityOf(url: String, requestedFlag: String): Quality = when {
        url.contains(".flac") -> Quality.LOSSLESS
        url.contains("MP3_320") -> Quality.EXHIGH
        url.contains("MP3_128") -> Quality.STANDARD
        requestedFlag == "SQ" || requestedFlag == "HQ" -> Quality.EXHIGH
        else -> Quality.STANDARD
    }

    /**
     * 列表接口不带时长，详情接口 resourceinfo.do 里才有 `length: "00:04:30"`。
     * 只在缺时长时按需调用，不是每首歌都请求。
     */
    override suspend fun enrichDuration(song: Song): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://c.musicapp.migu.cn/MIGUM2.0/v1.0/content/resourceinfo.do"
                .toHttpUrl().newBuilder()
                .addQueryParameter("resourceType", "2")
                .addQueryParameter("resourceId", song.id)
                .build()
            val req = Request.Builder().url(url).get().apply {
                headers().forEach { (k, v) -> header(k, v) }
            }.build()
            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = MiguCrypto.decode(resp.body.bytes(), resp.header("signature"))
                val root = json.parseToJsonElement(String(body, Charsets.UTF_8)).jsonObject
                val first = root["resource"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@use null
                first["lrcUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?.let { lrcUrls[song.id] = it }
                parseClock(first["length"]?.jsonPrimitive?.contentOrNull)
            }
        }.getOrNull()
    }

    /** "00:04:30" / "04:30" → 毫秒 */
    private fun parseClock(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val parts = value.split(":")
        if (parts.size !in 2..3) return null
        val nums = parts.mapNotNull { it.trim().toLongOrNull() }
        if (nums.size != parts.size) return null
        val seconds = if (nums.size == 3) nums[0] * 3600 + nums[1] * 60 + nums[2]
        else nums[0] * 60 + nums[1]
        return seconds.takeIf { it > 0 }?.times(1000)
    }

    override suspend fun lyric(song: Song): String? = withContext(Dispatchers.IO) {
        val lrcUrl = lrcUrls[song.id] ?: return@withContext null
        runCatching {
            val req = Request.Builder().url(lrcUrl).get()
                .header("Referer", "https://y.migu.cn/")
                .build()
            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body.string().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    companion object {
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36"
        private const val SEARCH_SWITCH =
            """{"song":1,"album":0,"singer":0,"tagSong":1,"mvSong":0,"bestShow":1}"""

        /** 高到低依次尝试；SQ 在匿名态常被降级为 mp3，取到哪个算哪个 */
        private val FORMATS = listOf(
            "ZQ" to "E",
            "SQ" to "E",
            "HQ" to "2",
            "PQ" to "2",
            "LQ" to "3",
        )
    }
}
