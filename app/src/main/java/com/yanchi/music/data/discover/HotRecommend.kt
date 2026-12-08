package com.yanchi.music.data.discover

import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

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

    private val json = Json { ignoreUnknownKeys = true }

    data class Card(
        val title: String,
        val subtitle: String,
        val keyword: String,
        val coverUrl: String?,
        /** 该标签下最热歌单的播放数，用于排序 */
        val heat: Long,
    )

    private fun get(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", "https://music.163.com/")
            .build()
        Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty body")
        }
    }

    /** 拉 6 张分类卡；整体失败返回 null，由界面退回内置列表 */
    suspend fun load(): List<Card>? = withContext(Dispatchers.IO) {
        runCatching {
            val tagsUrl = "https://music.163.com/api/playlist/hottags"
            val tagsRoot = json.parseToJsonElement(get(tagsUrl)).jsonObject
            val tags = tagsRoot["tags"]?.jsonArray?.mapNotNull { it.jsonObject.str("name") }
                ?.take(8) ?: emptyList()
            if (tags.isEmpty()) return@runCatching null

            tags.mapNotNull { tag ->
                runCatching {
                    val url = "https://music.163.com/api/playlist/list".toHttpUrl().newBuilder()
                        .addQueryParameter("cat", tag)
                        .addQueryParameter("order", "hot")
                        .addQueryParameter("limit", "1")
                        .addQueryParameter("offset", "0")
                        .build()
                    val root = json.parseToJsonElement(get(url.toString())).jsonObject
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
                }.getOrNull()
            }.sortedByDescending { it.heat }.take(6)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
}
