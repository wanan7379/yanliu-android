package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import com.yanchi.music.core.json.AppJson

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


    private fun fetch(): String =
        Http.newCall(URL, mapOf("User-Agent" to Http.UA, "Referer" to "https://music.163.com/")).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("empty body")
        }

    /**
     * 进音乐页用的曲库：网易云热歌榜 + **其他平台自己的榜**（酷狗 TOP500 / QQ 热歌…）+ 推荐新音乐。
     *
     * 以前只有网易云一家：同一批歌、同一个站，别的平台明明有榜也没人去问。
     * 现在跨平台那一路由 [ChartHub] 出，各源轮转混合、每首仍归它自己的源，播放时按源取流。
     *
     * 热榜与跨源榜**并发**拉：多打两个请求，但不能让进页多等一轮。
     * 哪一路失败都只当空——一个站挂了不该让音乐页打不开。
     */
    suspend fun load(context: Context, limit: Int = 40): Hit? = io {
        // 网易云关掉之后，它那一路榜不再请求；剩下的跨源榜 + 推荐照样能铺一屏。
        // 以前这里无条件拉网易云榜，用户一关源首页就空，看着像「关了网易云 App 就废了」。
        val neteaseOn = SourceToggle.isEnabled("netease")
        val (hot, cross) = coroutineScope {
            val hotJob = async { if (!neteaseOn) null else loadHot(context, limit) }
            val crossJob = async {
                runCatching { ChartHub.hot(24) }
                    .onFailure { YLog.w("hot", "跨源热榜失败：${it.message}") }
                    .getOrDefault(emptyList())
            }
            hotJob.await() to crossJob.await()
        }
        val rec = runCatching { Recommend.load(20) }.getOrDefault(emptyList())
        val base = hot?.songs.orEmpty()
        if (base.isEmpty() && cross.isEmpty() && rec.isEmpty()) return@io null
        val mixed = mix(base, cross, rec)
        YLog.i(
            "hot",
            "进页曲库 网易云榜${base.size}${if (neteaseOn) "" else "（源已关，跳过）"} + 跨平台${cross.size}（${cross.map { it.sourceId }.distinct().joinToString("/")}）" +
                " + 推荐${rec.size} -> ${mixed.size} 首",
        )
        // 网易云榜没来时，标题就写「哪个源的热歌」——用户点开设置后一眼能看出首页现在是谁在出歌
        val who = SourceRegistry.primary(SourceSlot.MUSIC)?.displayName
        Hit(hot?.title ?: (who?.let { "$it 热歌" } ?: "热歌"), hot?.coverUrl, mixed)
    }

    /**
     * 排列顺序：网易云榜前 12 首打散开头（有名气但不固定顺序）→ 跨平台榜（轮转已排好）→ 推荐 → 榜剩余。
     *
     * 去重键改成 `sourceId + id`：同一首歌在酷狗和 QQ 是两条**不同**的可播资源，
     * 归到一个键上会白白砍掉一条，跨平台就成了「看起来接了、其实只剩一家」。
     */
    private fun mix(hot: List<Song>, cross: List<Song>, rec: List<Song>): List<Song> {
        val rnd = java.util.Random(System.currentTimeMillis())
        fun key(s: Song) = s.sourceId + "|" + s.id
        val hotUnique = hot.distinctBy(::key).shuffled(rnd)
        val seen = hotUnique.map(::key).toHashSet()
        val crossUnique = cross.filter { seen.add(key(it)) }
        val recUnique = rec.filter { seen.add(key(it)) }.shuffled(rnd)
        // 开头那 12 首以前固定给网易云榜。网易云已降级，改成「音乐主力源的歌先出场」：
        // 主力源是酷狗时开头就该是酷狗的榜，而不是继续由网易云占了门面。
        val leadId = SourceRegistry.primary(SourceSlot.MUSIC)?.id
            ?: com.yanchi.music.core.source.PrimarySource.of(SourceSlot.MUSIC)
        val rest = (hotUnique + crossUnique)
        val head = if (leadId == null) hotUnique.take(12)
        else rest.filter { it.sourceId == leadId }.distinctBy(::key).take(12).ifEmpty { hotUnique.take(12) }
        return (head + crossUnique + recUnique + hotUnique.drop(12)).distinctBy(::key)
    }

    /** 拉热歌榜，取前 [limit] 首；失败返回 null（会回退到半小时缓存） */
    private suspend fun loadHot(context: Context, limit: Int = 40): Hit? = io {
        val hit = runCatching {
            val root = AppJson.parseToJsonElement(fetch()).jsonObject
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
                    // 源必须一起存：混进来的酷狗/QQ 歌只有配着自己的源才播得响，
                    // 存丢了就会在离线重启后被当成网易云去找，必然 404
                    put("sourceId", s.sourceId)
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
                    sourceId = s.optString("sourceId").takeIf { it.isNotBlank() } ?: "netease",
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
