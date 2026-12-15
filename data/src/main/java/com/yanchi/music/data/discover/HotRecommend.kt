package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io

import android.content.Context
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.json.AppJson

/**
 * 发现页的「分类卡」从网易云现拉，不写死。
 *
 * 实测接口（2026-12-09，匿名可访问）：
 *  GET /api/playlist/hottags                     -> tags[]，真实热门标签（华语/流行/摇滚/民谣/电子/...）
 *  GET /api/playlist/list?cat=<tag>&order=hot    -> playlists[]，带 name / coverImgUrl / playCount
 *
 * 卡片标题用标签本身，副标题用该标签下最热歌单的名字，点卡就拿标签去搜。
 * 任何一步失败都回退到内置卡片，不显示空态。
 */
object HotRecommend {


    data class Card(
        val title: String,
        val subtitle: String,
        val keyword: String,
        val coverUrl: String?,
        /** 该标签下最热歌单的播放数，用于排序 */
        val heat: Long,
    )

    private fun get(url: String): String =
        Http.newCall(url, mapOf("User-Agent" to Http.UA, "Referer" to "https://music.163.com/")).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("empty body")
        }

    /** 拉 6 张分类卡；整体失败返回 null，由界面退回内置列表 */
    suspend fun load(): List<Card>? = io {
        runCatching {
            val tagsUrl = "https://music.163.com/api/playlist/hottags"
            val tagsRoot = AppJson.parseToJsonElement(get(tagsUrl)).jsonObject
            val tags = tagsRoot["tags"]?.jsonArray?.mapNotNull { it.jsonObject.str("name") }
                ?.take(8) ?: emptyList()
            com.yanchi.music.core.log.YLog.i("discover", "推荐卡 tags ${tags.size} 个: ${tags.joinToString("/")}")
            if (tags.isEmpty()) return@runCatching null

            tags.mapNotNull { tag ->
                runCatching {
                    val url = "https://music.163.com/api/playlist/list".toHttpUrl().newBuilder()
                        .addQueryParameter("cat", tag)
                        .addQueryParameter("order", "hot")
                        .addQueryParameter("limit", "1")
                        .addQueryParameter("offset", "0")
                        .build()
                    val root = AppJson.parseToJsonElement(get(url.toString())).jsonObject
                    val p = root["playlists"]?.jsonArray?.firstOrNull()?.jsonObject
                    val name = p?.str("name")
                    val cover = p?.str("coverImgUrl")
                    val heat = p?.get("playCount")?.jsonPrimitive?.longOrNull ?: 0L
                    Card(
                        title = tag,
                        subtitle = name ?: "该标签下最热的歌单",
                        keyword = tag,
                        coverUrl = cover,
                        heat = heat,
                    )
                }.getOrNull().also { c ->
                    if (c == null) com.yanchi.music.core.log.YLog.w("discover", "推荐卡 [$tag] 解析为空")
                }
            }.sortedByDescending { it.heat }.take(6).also {
                com.yanchi.music.core.log.YLog.i("discover", "推荐卡拼出 ${it.size} 张")
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    // ---- 本地缓存：拿到过一次就存两小时，过期才重新拉；下拉刷新强制跳过 ----

    private const val PREF = "yanting_discover"
    private const val KEY_JSON = "cards"
    private const val KEY_TS = "cards_ts"
    private const val TTL_MS = 2 * 60 * 60 * 1000L

    /** 只读：两小时内有效才返回，过期的旧数据不再拿来顶（用户要的是「过期就刷新」） */
    fun cached(context: Context): List<Card>? {
        val pref = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val ts = pref.getLong(KEY_TS, 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > TTL_MS) return null
        val raw = pref.getString(KEY_JSON, null) ?: return null
        return decode(raw)
    }

    fun save(context: Context, cards: List<Card>) {
        if (cards.isEmpty()) return
        val arr = JSONArray()
        cards.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("title", c.title)
                    put("subtitle", c.subtitle)
                    put("keyword", c.keyword)
                    put("coverUrl", c.coverUrl ?: "")
                    put("heat", c.heat)
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, arr.toString())
            .putLong(KEY_TS, System.currentTimeMillis())
            .apply()
    }

    private fun decode(raw: String): List<Card>? = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title")
                if (title.isBlank()) continue
                add(
                    Card(
                        title = title,
                        subtitle = o.optString("subtitle"),
                        keyword = o.optString("keyword").ifBlank { title },
                        coverUrl = o.optString("coverUrl").takeIf { it.startsWith("http") },
                        heat = o.optLong("heat"),
                    )
                )
            }
        }.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
