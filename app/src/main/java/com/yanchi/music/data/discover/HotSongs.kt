package com.yanchi.music.data.discover

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 音乐页的「自动热歌」曲库：进音乐页时如果播放台是空的，拉这份榜单直接开播。
 *
 * 实测接口（2026-12-09，匿名可访问，200 首）：
 *  GET https://music.163.com/api/playlist/detail?id=3778678
 *      -> result.name=热歌榜、result.coverImageUrl、result.tracks[]
 *      每首：id / name / artists[0].name / album.name / album.picUrl / duration
 *
 * 注意这里用的是网页版结构（artists / album / duration），和 /api/search 的
 * ar / al / dt 不同，别混着解析。
 */
object HotSongs {

    private const val PLAYLIST_ID = "3778678"
    private const val URL = "https://music.163.com/api/playlist/detail?id=$PLAYLIST_ID"

    data class Hit(
        val title: String,
        val coverUrl: String?,
        val songs: List<Song>,
    )

    private val json = Json { ignoreUnknownKeys = true }

    private fun fetch(): String {
        val req = Request.Builder()
            .url(URL)
            .header("User-Agent", Http.UA)
            .header("Referer", "https://music.163.com/")
            .get()
            .build()
        Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    /**
     * 进音乐页用的曲库：热歌榜 + 网易云推荐新音乐，混合去重后再打散。
     * 只拉热榜的话每次都是同一批歌、同一首开播，掺一批推荐就不会每次撞脸。
     */
    suspend fun load(context: Context, limit: Int = 40): Hit? = withContext(Dispatchers.IO) {
        val hot = loadHot(context, limit) ?: return@withContext null
        val rec = Recommend.load(20)
        val mixed = mix(hot.songs, rec)
        YLog.i("hot", "进页曲库 热榜${hot.songs.size} + 推荐${rec.size} -> ${mixed.size} 首")
        Hit(hot.title, hot.coverUrl, mixed)
    }

    /** 热歌榜前 12 首打散放开头（有名气但不固定顺序），后面先插推荐、再接热榜剩余 */
    private fun mix(hot: List<Song>, rec: List<Song>): List<Song> {
        val rnd = java.util.Random(System.currentTimeMillis())
        val hotUnique = hot.distinctBy { it.id }.shuffled(rnd)
        val hotIds = hot.map { it.id }.toSet()
        val recUnique = rec.distinctBy { it.id }.filter { it.id !in hotIds }.shuffled(rnd)
        return (hotUnique.take(12) + recUnique + hotUnique.drop(12)).distinctBy { it.id }
    }

    /** 拉热歌榜，取前 [limit] 首；失败返回 null（会回退到半小时缓存） */
    private suspend fun loadHot(context: Context, limit: Int = 40): Hit? = withContext(Dispatchers.IO) {
        val hit = runCatching {
            val root = json.parseToJsonElement(fetch()).jsonObject
            val code = root["code"]?.jsonPrimitive?.contentOrNull
            if (code != null && code != "200") {
                YLog.w("hot", "热歌榜 code=$code")
                return@runCatching null
            }
            val result = root["result"]?.jsonObject ?: return@runCatching null
            val name = result["name"]?.jsonPrimitive?.contentOrNull ?: "热歌榜"
            val cover = result["coverImageUrl"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("http") }
            val tracks = result["tracks"] as? JsonArray ?: return@runCatching null
            val songs = tracks.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val artist = (o["artists"] as? JsonArray)?.joinToString(", ") {
                    it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty()
                val album = o["album"] as? JsonObject
                Song(
                    id = id.toString(),
                    sourceId = "netease",
                    title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    artist = artist,
                    album = album?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    coverUrl = album?.get("picUrl")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.startsWith("http") },
                    durationMs = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }.take(limit)
            if (songs.isEmpty()) null else Hit(name, cover, songs)
        }.getOrNull()

        if (hit != null) {
            YLog.i("hot", "热歌榜 ${hit.songs.size} 首（${hit.title}）")
            save(context, hit)
        } else {
            YLog.w("hot", "热歌榜没拉到，试缓存")
        }
        hit ?: cached(context)
    }

    // ---- 缓存：拉到过一次就留半小时，冷启动进音乐页不用再等一次网络 ----

    private const val PREF = "yanting_hot"
    private const val KEY_JSON = "hot"
    private const val KEY_TS = "hot_ts"
    private const val TTL_MS = 30 * 60 * 1000L

    private fun save(context: Context, hit: Hit) {
        val arr = JSONArray()
        hit.songs.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("artist", s.artist)
                    put("album", s.album)
                    put("coverUrl", s.coverUrl ?: "")
                    put("durationMs", s.durationMs)
                }
            )
        }
        val payload = JSONObject().apply {
            put("title", hit.title)
            put("coverUrl", hit.coverUrl ?: "")
            put("songs", arr)
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, payload.toString())
            .putLong(KEY_TS, System.currentTimeMillis())
            .apply()
    }

    fun cached(context: Context): Hit? {
        val pref = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val ts = pref.getLong(KEY_TS, 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > TTL_MS) return null
        val raw = pref.getString(KEY_JSON, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("songs") ?: return null
            val songs = (0 until arr.length()).mapNotNull { i ->
                val s = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = s.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Song(
                    id = id,
                    sourceId = "netease",
                    title = s.optString("title"),
                    artist = s.optString("artist"),
                    album = s.optString("album"),
                    coverUrl = s.optString("coverUrl").takeIf { it.startsWith("http") },
                    durationMs = s.optLong("durationMs"),
                )
            }
            if (songs.isEmpty()) null
            else Hit(o.optString("title", "热歌榜"), o.optString("coverUrl").takeIf { it.startsWith("http") }, songs)
        }.getOrNull()
    }
}
