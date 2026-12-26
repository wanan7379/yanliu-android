package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.json.AppJson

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


    /**
     * 推荐池：网易云新歌 + 网易云随机榜一段 + **其他平台榜的一段**（[ChartHub.shuffle]）。
     *
     * 补队列这条路上，单靠网易云会一直往队列里塞同几家的歌；掺上酷狗/QQ 的榜，
     * 队列补出来的东西才不像「只装了一个 App」。跨源那一路失败就当空，不影响补队列。
     */
    suspend fun load(limit: Int = 20, sources: List<MusicSource>? = null): List<Song> = io {
        // 网易云被关掉之后就不能再偷偷请求它：用户关源是为了不看见这个站的内容，
        // 继续在补队列时塞网易云的歌，等于开关只关了个样子。
        val neteaseOn = SourceToggle.isEnabled("netease")
        val (fresh, top, cross) = coroutineScope {
            val a = async { if (!neteaseOn) emptyList() else runCatching { newsong(limit) }.getOrDefault(emptyList()) }
            val b = async { if (!neteaseOn) emptyList() else runCatching { topSlice() }.getOrDefault(emptyList()) }
            val c = async {
                runCatching { ChartHub.shuffle(limit, sources) }
                    .onFailure { YLog.w("hot", "跨源推荐失败：${it.message}") }
                    .getOrDefault(emptyList())
            }
            Triple(a.await(), b.await(), c.await())
        }
        // 去重键带源：不同平台的同名单曲是两条可播资源，不能互相顶掉
        val net = (fresh + top).distinctBy { it.sourceId + "|" + it.id }
        val mixed = blend(net, cross.distinctBy { it.sourceId + "|" + it.id }, limit)
        YLog.i(
            "hot",
            "推荐池 ${mixed.size} 首（新歌 ${fresh.size} + 网易云榜 ${top.size} + 跨平台 ${cross.size}" +
                (if (cross.isEmpty()) "" else "：${cross.map { it.sourceId }.distinct().joinToString("/")}") + "）",
        )
        mixed
    }

    /**
     * 网易云为主、跨平台按比例掺：每两首网易云跟一首别的平台的。
     *
     * 早先的写法是 `(fresh + top + cross)` 直接拼——跨平台那 12 首被排在 40 多首网易云后面，
     * 补队列时永远轮不到，等于白接。**混排不能只在数据里混，得在顺序上混。**
     * 而且拼完必须按 [limit] 截断：不截断的话调用方要 20 首拿到 54 首。
     */
    private fun blend(net: List<Song>, cross: List<Song>, limit: Int): List<Song> {
        if (cross.isEmpty()) return net.take(limit)
        if (net.isEmpty()) return cross.take(limit)
        val out = ArrayList<Song>(limit)
        var i = 0
        var j = 0
        while (out.size < limit && (i < net.size || j < cross.size)) {
            repeat(2) { if (i < net.size && out.size < limit) out += net[i++] }
            if (j < cross.size && out.size < limit) out += cross[j++]
        }
        return out
    }

    private fun fetch(url: String): String =
        Http.newCall(url, mapOf("User-Agent" to Http.UA, "Referer" to "https://music.163.com/")).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("empty body")
        }

    private fun newsong(limit: Int): List<Song> {
        val root = AppJson.parseToJsonElement(fetch(NEWSONG + limit)).jsonObject
        val arr = root["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el -> songOf(el as? JsonObject) }
    }

    /** 随机挑一个榜，从榜里随机偏移截 30 首：同一个榜每次进来也不完全是同一段 */
    private fun topSlice(): List<Song> {
        val id = TOP_IDS.random()
        val root = AppJson.parseToJsonElement(fetch(TOP + id)).jsonObject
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
