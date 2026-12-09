package com.yanchi.music.data.search

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/**
 * 搜索页的「热门搜索」。
 *
 * 以前是写死的 10 个词（HOT_WORDS），半年过去还是那几个，等于摆设。
 * 这里改吃 B 站搜索广场：
 *   GET https://api.bilibili.com/x/web-interface/search/square?limit=10
 * 实测 2026-12-10 免登录 200，返回当天真实热搜（第一条是「英国明年实施未成年人社媒禁令」），
 * 带 referer 才给数据，不带会被拦。
 *
 * 只有这一处来源、且没有更稳的备选，所以拿不到就退回 [fallback]，
 * 页面上会显示「热词没拉到，先按这些看」，不假装是实时榜单。
 */
object HotWords {

    private val json = Json { ignoreUnknownKeys = true }

    /** 上一次成功拉到的词，进程内复用，避免每开一次搜索页都打一次网络 */
    @Volatile
    private var cache: List<String> = emptyList()

    val fallback = listOf(
        "晴天", "海阔天空", "起风了", "夜曲", "富士山下",
        "七里香", "稻香", "告白气球", "小幸运", "平凡之路",
    )

    /** true 表示这次拿的是真实热搜榜；false 表示走兜底 */
    data class Result(val words: List<String>, val live: Boolean)

    suspend fun load(force: Boolean = false): Result = withContext(Dispatchers.IO) {
        if (!force && cache.isNotEmpty()) return@withContext Result(cache, true)
        val words = runCatching { fetchBilibili() }.getOrElse { e ->
            YLog.w("hotwords", "B 站热搜没拿到: ${e.message}")
            emptyList()
        }
        if (words.size >= 6) {
            cache = words
            YLog.i("hotwords", "热搜 ${words.size} 条: ${words.joinToString("/")}")
            Result(words, true)
        } else {
            Result(fallback, false)
        }
    }

    private fun fetchBilibili(): List<String> {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/search/square?limit=10")
            .header("User-Agent", Http.UA)
            .header("Referer", "https://www.bilibili.com/")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        return Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body.string()
            val root = json.parseToJsonElement(body).jsonObject
            if (root["code"]?.jsonPrimitive?.contentOrNull != "0") {
                error("code=${root["code"]}")
            }
            val list = root["data"]?.jsonObject?.get("trending")?.jsonObject?.get("list")?.jsonArray
                ?: return emptyList()
            list.mapNotNull { it.jsonObject["keyword"]?.jsonPrimitive?.contentOrNull?.trim() }
                .filter { it.isNotBlank() }
        }
    }
}
