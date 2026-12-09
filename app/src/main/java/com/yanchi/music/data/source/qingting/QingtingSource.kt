package com.yanchi.music.data.source.qingting

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

/**
 * 蜻蜓FM（0.13.27 接入）。原来是「接口要 qingting_id + access_token，未登录用不了」，
 * 实测 2026-12-10 免登录三条链路全通：
 *
 *  搜索  GET https://webapi.qingting.fm/api/mobile/search/keyword/<关键词>
 *        → {"all":{"total":1487,"data":[...]},
 *           "channels":{...},"programs":{...},"podcasters":{...},"live":{...}}
 *        节目项 type=program_ondemand，带 parent_id（=频道/专辑 id），没有时长字段。
 *  取流  GET https://webapi.qingting.fm/api/mobile/channels/<ch>/programs/<pid>
 *        → programInfo.{title, duration(秒), saleStatus("free"), audioUrl}
 *        audioUrl = https://audio.qtfm.cn/audiostream/redirect/<ch>/<pid>?device_id=MOBILESITE&t=..&sign=..
 *        实测 302 到 https://vohwod-client-sign.qtfm.cn/m4a/xxx.m4a，Range 返回 206 audio/mpeg，能播。
 *
 * 说明：这里只把「节目」当搜索结果（能直接播）；专辑（channel）卡要节目列表接口，
 * 那个接口必须以某个 pid 为锚点，暂时没做卡片，只保留节目这条线。
 */
class QingtingSource : MusicSource {

    override val id = "qingting"
    override val displayName = "蜻蜓FM"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val ua =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    private fun get(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Referer", "https://www.qingting.fm/")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            // 站点搜索一次给 20 条混排，没有可用的分页参数，翻页就重复了，所以只看第一页
            val url = "https://webapi.qingting.fm/api/mobile/search/keyword/"
                .toHttpUrl().newBuilder()
                .addPathSegment(keyword)
                .build().toString()
            val body = runCatching { get(url) }.getOrElse {
                YLog.w(id, "搜索失败 $keyword: ${it.message}")
                return@withContext emptyList()
            }
            val arr = runCatching {
                json.parseToJsonElement(body).jsonObject["all"]?.jsonObject?.get("data")?.jsonArray
            }.getOrNull() ?: return@withContext emptyList()

            val songs = arr.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                .filter { it["type"]?.jsonPrimitive?.contentOrNull.orEmpty().startsWith("program") }
                .mapNotNull { o ->
                    val pid = o["id_str"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val ch = o["parent_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    Song(
                        id = pid,
                        sourceId = id,
                        title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        // 搜索结果不直接给主播名，description 是「来自专辑《xxx》」
                        artist = o["description"]?.jsonPrimitive?.contentOrNull
                            ?.removePrefix("来自专辑")?.trim()?.trim('《', '》').orEmpty()
                            .ifBlank { "蜻蜓FM" },
                        album = "",
                        coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull
                            ?.substringBefore("!")?.replace("http://", "https://"),
                        durationMs = 0L,
                        extra = "$ch|$pid",
                    )
                }
                .filter { it.title.isNotBlank() }
                .take(size)
            YLog.i(id, "搜索 $keyword -> ${songs.size} 条节目（第一页）")
            songs
        }

    /** 现解析音频地址；同时返回时长给列表补 */
    private fun fetchProgram(song: Song): kotlinx.serialization.json.JsonObject? {
        val ch = song.extra.substringBefore('|')
        val pid = song.extra.substringAfter('|', song.id)
        if (ch.isBlank() || pid.isBlank()) return null
        val body = runCatching {
            get("https://webapi.qingting.fm/api/mobile/channels/$ch/programs/$pid")
        }.getOrElse {
            YLog.w(id, "节目详情失败 ${song.title}: ${it.message}")
            return null
        }
        return runCatching {
            json.parseToJsonElement(body).jsonObject["programInfo"]?.jsonObject
        }.getOrNull()
    }

    override suspend fun enrichDuration(song: Song): Long? = withContext(Dispatchers.IO) {
        val info = fetchProgram(song) ?: return@withContext null
        val sec = info["duration"]?.jsonPrimitive?.intOrNull ?: return@withContext null
        sec.toLong() * 1000L
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val info = fetchProgram(song) ?: return@withContext null
            val sale = info["saleStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val audio = info["audioUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (audio.isBlank()) {
                YLog.w(id, "没给播放地址（saleStatus=$sale）: ${song.title}")
                return@withContext null
            }
            if (sale != "free") YLog.i(id, "非免费内容 saleStatus=$sale，先试播: ${song.title}")
            YLog.i(id, "直链 ${song.title} -> ${audio.take(70)}…")
            StreamInfo(
                url = audio.replace("http://", "https://"),
                quality = Quality.HIGH,
                sizeBytes = 0L,
                format = "m4a",
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
