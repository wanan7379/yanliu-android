package com.yanchi.music.core.net

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 封面补全。
 *
 * 为什么需要：不少源（夸克分享包、电台、部分 CMS 站）给的 Song 里压根没有封图，
 * 播完落进「最近播放」就成一块黑方块。这里用网易云搜索（带登录 Cookie，否则 -462）
 * 按「歌名 + 歌手」找回真实封面。
 *
 * 红线：只在「匹配得上」时返回，宁缺毋滥——封面张冠李戴比空白更糟。
 * 匹配规则：歌名归一化后相等 / 互相包含，且歌手（或标题里 "歌手-歌名" 拆出的歌手）能对上。
 * 匹配不上返回 null，UI 走占位图。
 */
object CoverResolver {
    private const val SEARCH_URL = "https://music.163.com/api/cloudsearch/pc"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 本次进程内已解析过的（title|artist → 封面或 "" 表示确认没有），避免列表反复请求 */
    private val memo = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun resolve(context: Context, title: String, artist: String): String? =
        withContext(Dispatchers.IO) {
            if (title.isBlank()) return@withContext null
            val key = normalize(title) + "|" + normalize(artist)
            memo[key]?.let { return@withContext it.ifBlank { null } }
            val url = query(title, artist)
            memo[key] = url.orEmpty()
            if (url != null) YLog.i("cover", "补到封面 ${title.take(30)} / ${artist.take(20)}")
            url
        }

    /**
     * 标题里常见「歌手-歌名」「歌名 - 歌手」的写法，拆出两半一起当搜索词，
     * 同时把「-」前的部分当候选歌手名（翻唱/电台标题里歌手常常只在这里出现）。
     */
    private fun splitTitle(title: String): Pair<List<String>, List<String>> {
        val idx = title.indexOfFirst { it == '-' || it == '—' || it == '–' }
        if (idx <= 1 || idx >= title.length - 2) return listOf(title.trim()) to emptyList()
        val left = title.substring(0, idx).trim()
        val right = title.substring(idx + 1).trim()
        return listOf(right, title) to listOf(left)
    }

    private fun query(title: String, artist: String): String? {
        val (keywords, titleArtists) = splitTitle(title)
        val artistPool = (listOf(artist) + titleArtists)
            .map { it.replace(Regex("[（(].*?[)）]"), "").trim() }
            .filter { it.isNotBlank() }

        for (kw in keywords) {
            val hit = searchOnce(kw, title, artistPool)
            if (hit != null) return hit
        }
        return null
    }

    private fun searchOnce(keyword: String, title: String, artistPool: List<String>): String? {
        val body = runCatching {
            val form = FormBody.Builder()
                .add("s", keyword)
                .add("type", "1")
                .add("limit", "6")
                .add("offset", "0")
                .build()
            val req = Request.Builder()
                .url(SEARCH_URL)
                .header("Referer", "https://music.163.com/")
                .post(form)
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    YLog.w("cover", "搜索 HTTP ${resp.code} kw=${keyword.take(24)}")
                    return@use null
                }
                resp.body.string()
            }
        }.onFailure { YLog.w("cover", "搜索异常 kw=${keyword.take(24)}: ${it.message}") }.getOrNull() ?: return null

        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val code = root["code"]?.jsonPrimitive?.intOrNull
        if (code != null && code != 200) {
            // -462 = 风控（没登录 Cookie），不是没搜到
            YLog.w("cover", "搜索 code=$code kw=${keyword.take(24)}")
            return null
        }
        val songs = root["result"]?.jsonObject?.get("songs")?.jsonArray ?: return null

        val wantTitle = normalize(title)
        for (el in songs) {
            val o = el.jsonObject
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: continue
            val pic = (o["al"] as? kotlinx.serialization.json.JsonObject)
                ?.get("picUrl")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("http") } ?: continue
            // 标题对得上：完全一致，或短的一方包含在长的一方里（"五个猎人" vs "（基础）30-1-4 五个猎人"）
            val nName = normalize(name)
            val titleOk = nName == wantTitle ||
                (wantTitle.length >= 3 && nName.contains(wantTitle)) ||
                (nName.length >= 3 && wantTitle.contains(nName))
            if (!titleOk) continue

            val singers = (o["ar"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                .orEmpty()
            // 歌手对不上就只在标题完全一致时接受（合集/电台条目歌手常常是主播，不是原唱）
            val artistOk = artistPool.any { a ->
                val na = normalize(a)
                na.isNotBlank() && singers.any { s ->
                    val ns = normalize(s)
                    ns.contains(na) || na.contains(ns)
                }
            }
            if (artistOk || nName == wantTitle) return pic
        }
        return null
    }

    private fun normalize(raw: String): String =
        raw.lowercase()
            .replace(Regex("[\\s　]"), "")
            .replace(Regex("[·•.,，。!！?？:：'\"“”‘’\\[\\]【】()（）_/\\\\|]"), "")
}
