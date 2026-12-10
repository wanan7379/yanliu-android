package com.yanchi.music.data.discover

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.IOException

/**
 * 网易云「推荐新音乐」+ 随机榜单一小截，组成一个会变的补充曲库。
 * 用途两件：进音乐页时掺进固定的热歌榜；队列播到快没歌时自动补。
 *
 * 实测（2026-12-10，带登录 Cookie，匿名也通）：
 *  - GET /api/personalized/newsong?limit=20  -> result[]，每项 { picUrl, song:{id,name,artists[],album{name,picUrl},duration} }
 *  - GET /api/toplist/detail                 -> list[] 65 个榜（飙升 19723756 / 新歌 3779629 / 原创 2884035 / 热歌 3778678）
 *  - GET /api/playlist/detail?id=<榜>        -> result.tracks[] 100 首，字段同 playlists/detail
 * 只靠 newsong 的话同一账号几乎每次都是那 20 首，补队列会补到重复，所以每次再随机抽一个榜的一小截。
 */
object Recommend {

    private const val NEWSONG = "https://music.163.com/api/personalized/newsong?limit="
    private const val TOP = "https://music.163.com/api/playlist/detail?id="

    /** 飙升 / 新歌 / 原创 / 热歌，四个榜轮流抽 */
    private val TOP_IDS = listOf(19723756L, 3779629L, 2884035L, 3778678L)

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(limit: Int = 20): List<Song> = withContext(Dispatchers.IO) {
        val fresh = runCatching { newsong(limit) }.getOrDefault(emptyList())
        val top = runCatching { topSlice() }.getOrDefault(emptyList())
        val all = (fresh + top).distinctBy { it.id }
        YLog.i("hot", "推荐池 ${all.size} 首（新歌 ${fresh.size} + 榜 ${top.size}）")
        all
    }

    private fun fetch(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", "https://music.163.com/")
            .get()
            .build()
        return Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("empty body")
        }
    }

    private fun newsong(limit: Int): List<Song> {
        val root = json.parseToJsonElement(fetch(NEWSONG + limit)).jsonObject
        val arr = root["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el -> songOf(el as? JsonObject) }
    }

    /** 随机挑一个榜，从榜里随机偏移截 30 首：同一个榜每次进来也不完全是同一段 */
    private fun topSlice(): List<Song> {
        val id = TOP_IDS.random()
        val root = json.parseToJsonElement(fetch(TOP + id)).jsonObject
        val tracks = (root["result"] as? JsonObject)?.get("tracks") as? JsonArray ?: return emptyList()
        if (tracks.isEmpty()) return emptyList()
        val offset = (0 until maxOf(1, tracks.size - 20)).random()
        return tracks.drop(offset).take(30).mapNotNull { el -> songOf(el as? JsonObject) }
    }

    /** newsong 的歌曲包在 song 里，榜单里是直接一层，这里两种都吃 */
    private fun songOf(o: JsonObject?): Song? {
        o ?: return null
        val s = (o["song"] as? JsonObject) ?: o
        val id = s["id"]?.jsonPrimitive?.longOrNull ?: return null
        val artist = (s["artists"] as? JsonArray)?.joinToString(", ") {
            it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }.orEmpty()
        val album = s["album"] as? JsonObject
        return Song(
            id = id.toString(),
            sourceId = "netease",
            title = s["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            artist = artist,
            album = album?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverUrl = (o["picUrl"]?.jsonPrimitive?.contentOrNull
                ?: album?.get("picUrl")?.jsonPrimitive?.contentOrNull)
                ?.takeIf { it.startsWith("http") },
            durationMs = s["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }
}
