package com.yanchi.music.data.source.qq

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

/**
 * QQ 音乐（musicdl 里的 QQMusicClient）。
 *
 * 原仓库取流靠三家第三方解析站，实测全部失效（2026-12-09）：
 *   api.vkeys.cn  → `cookie异常：账号被风控无法获取`
 *   api.xingmian.bbroot.com → 404
 *   api.xcvts.cn  → `接口已下架或不存在`
 * 所以这里改为只走官方：
 *   搜索  GET https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=&n=&w=&format=json   （免登录，实测 code=0）
 *   歌词  GET https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=&format=json&nobase64=1 （免登录）
 *   取流  GET https://u.y.qq.com/cgi-bin/musicu.fcg  module=music.vkey.GetVkeyURL.Play
 *        → 实测无登录态一律 `code=500003, subcode=860100005`，所以**必须先在音源中心登录 QQ 音乐**
 *          （要 y.qq.com 域下的 qm_keyst / uin），登录后官方才会下发 purl。
 *        拿不到 purl 时按「需登录」如实返回，不伪造链接。
 */
class QQSource : MusicSource {
    override val id = "qq"
    override val displayName = "QQ音乐"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun get(url: String, referer: String = "https://y.qq.com/"): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", referer)
            .build()
        Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    override fun supportedQualities(): List<Quality> =
        listOf(Quality.LOSSLESS, Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    /** 有登录态才谈得上取流；界面靠这个提示「先去登录」 */
    fun loggedIn(): Boolean {
        val cookie = CookieStore.cookieFor("y.qq.com").orEmpty()
        return cookie.contains("qm_keyst") || cookie.contains("qqmusic_key") || cookie.contains("uin=")
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
                    .addQueryParameter("p", (page + 1).toString())
                    .addQueryParameter("n", size.coerceIn(1, 30).toString())
                    .addQueryParameter("w", keyword)
                    .addQueryParameter("format", "json")
                    .addQueryParameter("t", "0")
                    .build()
                val root = json.parseToJsonElement(get(url.toString())).jsonObject
                if (root["code"]?.jsonPrimitive?.intOrNull != 0) return@runCatching emptyList()
                val list = root["data"]?.jsonObject?.get("song")?.jsonObject?.get("list")?.jsonArray
                    ?: return@runCatching emptyList()
                list.mapNotNull { el ->
                    val o = el.jsonObject
                    val mid = o.str("songmid") ?: return@mapNotNull null
                    val name = o.str("songname")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val albumMid = o.str("albummid").orEmpty()
                    val extra = JsonObject(
                        mapOf(
                            "albumMid" to lit(albumMid),
                            "mediaMid" to lit(o.str("media_mid").orEmpty()),
                            "interval" to lit((o["interval"]?.jsonPrimitive?.intOrNull ?: 0).toString()),
                        )
                    )
                    Song(
                        id = "qq:$mid",
                        sourceId = id,
                        title = name,
                        artist = (o["singer"] as? JsonArray)
                            ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                            ?.joinToString(" / ")
                            ?.ifBlank { "未知歌手" } ?: "未知歌手",
                        album = o.str("albumname").orEmpty(),
                        coverUrl = coverOfAlbum(albumMid),
                        durationMs = (o["interval"]?.jsonPrimitive?.intOrNull ?: 0) * 1000L,
                        extra = extra.toString(),
                    )
                }
            }.onFailure {
                com.yanchi.music.core.log.YLog.w("qq", "搜索失败 ${keyword.take(20)}: ${it.message}")
            }.getOrDefault(emptyList())
        }

    private fun coverOfAlbum(albumMid: String): String? =
        if (albumMid.isBlank()) null else "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg"

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            if (!loggedIn()) {
                com.yanchi.music.core.log.YLog.w("qq", "未登录 QQ 音乐，取流跳过：${song.title}")
                return@withContext null
            }
            val mid = song.id.removePrefix("qq:")
            val extra = runCatching { json.parseToJsonElement(song.extra).jsonObject }.getOrNull()
            val mediaMid = extra?.str("mediaMid").orEmpty().ifBlank { mid }

            // 官方 vkey 接口：请求体照网页端的 comm 结构，uin 取自登录 Cookie
            val uin = Regex("""(?:^|;\s*)(?:uin|wxuin)=([^;]+)""")
                .find(CookieStore.cookieFor("y.qq.com").orEmpty())?.groupValues?.get(1)
                ?.trim()?.trimStart('o', '0')?.ifBlank { "0" } ?: "0"
            val payload = "{\"req_0\":{\"module\":\"music.vkey.GetVkeyURL.Play\",\"method\":\"GetUrl\",\"param\":{\"guid\":\"10000\",\"songmid\":[\"" +
                mid + "\"],\"songtype\":[0],\"uin\":\"" + uin + "\",\"loginflag\":1,\"platform\":\"20\"}},\"comm\":{\"uin\":\"" +
                uin + "\",\"format\":\"json\",\"ct\":24,\"cv\":0,\"needNewCode\":0}}"
            val url = "https://u.y.qq.com/cgi-bin/musicu.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("format", "json")
                .addQueryParameter("data", payload)
                .build()
            runCatching {
                val root = json.parseToJsonElement(get(url.toString())).jsonObject
                val req0 = root["req_0"]?.jsonObject
                val code = req0?.get("code")?.jsonPrimitive?.intOrNull ?: -1
                if (code != 0) {
                    com.yanchi.music.core.log.YLog.w("qq", "vkey code=$code sub=${req0?.get("subcode")} ${song.title} mediaMid=$mediaMid")
                    return@runCatching null
                }
                val info = req0?.get("data")?.jsonObject?.get("midurlinfo")?.jsonArray?.firstOrNull()?.jsonObject
                val purl = info?.str("purl").orEmpty()
                if (!purl.startsWith("http")) return@runCatching null
                StreamInfo(
                    url = purl,
                    quality = Quality.STANDARD,
                    sizeBytes = 0L,
                    format = purl.substringBefore('?').substringAfterLast('.', "mp3").ifBlank { "mp3" },
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "https://y.qq.com/",
                    ),
                )
            }.onFailure {
                com.yanchi.music.core.log.YLog.w("qq", "取流失败 ${song.title.take(20)}: ${it.message}")
            }.getOrNull()
        }

    override suspend fun lyric(song: Song): String? = withContext(Dispatchers.IO) {
        runCatching {
            val mid = song.id.removePrefix("qq:")
            val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("songmid", mid)
                .addQueryParameter("format", "json")
                .addQueryParameter("nobase64", "1")
                .addQueryParameter("g_tk", "5381")
                .build()
            val root = json.parseToJsonElement(get(url.toString(), "https://y.qq.com/portal/player.html")).jsonObject
            root.str("lyric")?.takeIf { it.contains("[0") }
        }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun lit(value: String) = kotlinx.serialization.json.JsonPrimitive(value)
}
