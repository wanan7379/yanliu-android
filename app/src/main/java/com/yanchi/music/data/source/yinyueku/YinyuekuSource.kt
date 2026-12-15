package com.yanchi.music.data.source.yinyueku

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * yinyueku.cn（musicdl 里的 YinyuekuMusicClient）—— 站名「音乐库」。
 *
 * 原清单里写的是「搜索接口返回空数组」，实测其实是 POST 参数没带全（2026-12-09 复核）：
 *  搜索  POST http://yinyueku.cn/api.php?  body: types=search / count / pages / name
 *        → JSON 数组：[{id, name, artist[], album, pic_id, source, sign, url_id, lyric_id, quark_ref}]
 *  取流  POST 同址 body: types=url & id & source & sign      → {"url": "https://...mp3"}
 *  封面  POST 同址 body: types=pic & id=pic_id & source & song & sign   → {"url": 300x300 图}
 *  歌词  POST 同址 body: types=lyric & id=lyric_id & source & song & sign → {"lyric": LRC}
 *
 * 直链实测 `206 audio/mpeg`，是网易云 CDN 的临时地址（每次现解析，不能缓存）。
 * sign 是搜索时一起下发的，一条结果一个，必须原样带回，这也是它不能只存 id 的原因。
 */
class YinyuekuSource : HttpSource() {
    override val id = "yinyueku"
    override val displayName = "音乐库"
    override val spec = SourceSpec(
        id = "yinyueku",
        displayName = "音乐库",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "音乐库 源",
        musicdlClient = "YinyuekuMusicClient",
        probeUrl = null,
        login = false,
    )

    private val base = "http://yinyueku.cn/api.php?"

    private fun post(fields: List<Pair<String, String>>): String {
        val body = fields.joinToString("&") { (k, v) ->
            k + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        val headers = mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "http://yinyueku.cn/",
            "Origin" to "http://yinyueku.cn",
            "X-Requested-With" to "XMLHttpRequest",
            "Accept" to "text/javascript, application/javascript, */*; q=0.01",
        )
        val media = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
        Http.newCall(base, headers, body = body.toRequestBody(media), raw = true).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            runCatching {
                val raw = post(
                    listOf(
                        "types" to "search",
                        "count" to size.coerceIn(1, 30).toString(),
                        "pages" to (page + 1).toString(),
                        "name" to keyword,
                    )
                )
                val arr = AppJson.parseToJsonElement(raw).jsonArray
                arr.mapNotNull { el ->
                    val o = el.jsonObject
                    val songId = o.str("id") ?: return@mapNotNull null
                    val sign = o.str("sign") ?: return@mapNotNull null
                    val source = o.str("source") ?: return@mapNotNull null
                    val name = o.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val extra = JsonObject(
                        mapOf(
                            "source" to lit(source),
                            "sign" to lit(sign),
                            "picId" to lit(o.str("pic_id").orEmpty()),
                            "lyricId" to lit(o.str("lyric_id").orEmpty()),
                        )
                    )
                    Song(
                        id = "yinyueku:$songId",
                        sourceId = id,
                        title = name,
                        artist = (o["artist"] as? JsonArray)
                            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            ?.joinToString(" / ")
                            ?.ifBlank { "未知歌手" } ?: "未知歌手",
                        album = o.str("album").orEmpty(),
                        // 列表不给封面，播放前 resolve 时会从 types=pic 补；这里留空走占位
                        coverUrl = null,
                        durationMs = 0L,
                        extra = extra.toString(),
                    )
                }
            }.onFailure {
                com.yanchi.music.core.log.YLog.w("yinyueku", "搜索失败 ${keyword.take(20)}: ${it.message}")
            }.getOrDefault(emptyList())
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            val extra = runCatching { AppJson.parseToJsonElement(song.extra).jsonObject }.getOrNull()
                ?: return@io null
            val songId = song.id.removePrefix("yinyueku:")
            runCatching {
                val raw = post(
                    listOf(
                        "types" to "url",
                        "id" to songId,
                        "source" to extra.str("source").orEmpty(),
                        "sign" to extra.str("sign").orEmpty(),
                    )
                )
                val url = AppJson.parseToJsonElement(raw).jsonObject.str("url").orEmpty()
                if (!url.startsWith("http")) return@runCatching null
                StreamInfo(
                    url = url,
                    quality = Quality.STANDARD,
                    sizeBytes = 0L,
                    format = url.substringBefore('?').substringAfterLast('.', "mp3").ifBlank { "mp3" },
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "http://yinyueku.cn/",
                    ),
                )
            }.onFailure {
                com.yanchi.music.core.log.YLog.w("yinyueku", "取流失败 ${song.title.take(20)}: ${it.message}")
            }.getOrNull()
        }

    /** 列表不带封面，播放页/通知卡要图时按 pic_id 现取一次 */
    suspend fun coverOf(song: Song): String? = io {
        val extra = runCatching { AppJson.parseToJsonElement(song.extra).jsonObject }.getOrNull()
            ?: return@io null
        val picId = extra.str("picId").orEmpty()
        if (picId.isBlank()) return@io null
        runCatching {
            val raw = post(
                listOf(
                    "types" to "pic",
                    "id" to picId,
                    "source" to extra.str("source").orEmpty(),
                    "song" to song.id.removePrefix("yinyueku:"),
                    "sign" to extra.str("sign").orEmpty(),
                )
            )
            AppJson.parseToJsonElement(raw).jsonObject.str("url")?.takeIf { it.startsWith("http") }
        }.getOrNull()
    }

    override suspend fun lyric(song: Song): String? = io {
        val extra = runCatching { AppJson.parseToJsonElement(song.extra).jsonObject }.getOrNull()
            ?: return@io null
        val lyricId = extra.str("lyricId").orEmpty()
        if (lyricId.isBlank()) return@io null
        runCatching {
            val raw = post(
                listOf(
                    "types" to "lyric",
                    "id" to lyricId,
                    "source" to extra.str("source").orEmpty(),
                    "song" to song.id.removePrefix("yinyueku:"),
                    "sign" to extra.str("sign").orEmpty(),
                )
            )
            AppJson.parseToJsonElement(raw).jsonObject.str("lyric")?.takeIf { it.contains("[0") }
        }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun lit(value: String) = kotlinx.serialization.json.JsonPrimitive(value)
}
