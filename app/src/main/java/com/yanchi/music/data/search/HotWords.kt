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
import java.util.concurrent.TimeUnit

/**
 * 搜索页的「热门搜索」。都不写死，两级：
 *
 *  1) 网易云热搜榜 GET https://music.163.com/api/search/hot?type=1
 *     实测 2026-12-10 免登录 200，返回 result.hots[10]，每项 first 就是搜索词
 *     （当天是「我不难过 / 谢谢一辈子 / Top Barry / 我好想你 …」），带 Referer 才给数据。
 *     它是榜单、不是联想词，最贴合这个位置。
 *  2) 兜底：小蜜蜂音乐网首页的「本周热门搜索」https://www.xmfwav.com/
 *     页面里一批 `<a href="/src/xxx" class="srckeytagN">词</a>`，也是真实曲库热词。
 *
 * 两级都拿不到时返回空，页面直接说「热词没取到」，不再摆一份假榜单。
 */
object HotWords {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 进程内缓存，避免每开一次搜索页打一次网络 */
    @Volatile
    private var cache: List<String> = emptyList()

    @Volatile
    private var cacheFrom: String = ""

    data class Result(
        val words: List<String>,
        /** 这一份从哪来：B 站热搜 / 小蜜蜂热榜 / 空 */
        val from: String = "",
    )

    suspend fun load(force: Boolean = false): Result = withContext(Dispatchers.IO) {
        if (!force && cache.isNotEmpty()) return@withContext Result(cache, cacheFrom)

        val nc = runCatching { fetchNetease() }.getOrElse {
            YLog.w("hotwords", "网易云热搜没拿到: ${it.message}")
            emptyList()
        }
        if (nc.size >= 6) return@withContext save(nc, "网易云热搜")

        val xmf = runCatching { fetchXmfwav() }.getOrElse {
            YLog.w("hotwords", "小蜜蜂热榜没拿到: ${it.message}")
            emptyList()
        }
        if (xmf.size >= 6) return@withContext save(xmf, "小蜜蜂热榜")

        YLog.w("hotwords", "两个热词来源都没拿到")
        Result(emptyList(), "")
    }

    private fun save(words: List<String>, from: String): Result {
        cache = words
        cacheFrom = from
        YLog.i("hotwords", "$from ${words.size} 条: ${words.joinToString("/")}")
        return Result(words, from)
    }

    private fun get(url: String, referer: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.UA)
            .header("Referer", referer)
            .header("Accept", "text/html,application/json,*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        Http.rawClient.newBuilder()
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
            .newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                return resp.body.string()
            }
    }

    private fun fetchNetease(): List<String> {
        val root = json.parseToJsonElement(
            get("https://music.163.com/api/search/hot?type=1", "https://music.163.com/")
        ).jsonObject
        if (root["code"]?.jsonPrimitive?.contentOrNull != "200") error("code=${root["code"]}")
        val hots = root["result"]?.jsonObject?.get("hots")?.jsonArray ?: return emptyList()
        return hots.mapNotNull { it.jsonObject["first"]?.jsonPrimitive?.contentOrNull?.trim() }
            .filter { it.isNotBlank() }
    }

    /** 小蜜蜂音乐网：只切「本周热门搜索」这块，别把别处热词混进来 */
    private fun fetchXmfwav(): List<String> {
        val html = get("https://www.xmfwav.com/", "https://www.xmfwav.com/")
        val start = html.indexOf("本周热门搜索").takeIf { it >= 0 } ?: 0
        val end = html.indexOf("最近更新", start).takeIf { it > start } ?: html.length
        val block = html.substring(start, end)
        val re = Regex("""href="/src/[^"]+"\s*class="srckeytag\d*">([^<]+)</a>""")
        return re.findAll(block).map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .toList()
            .distinct()
            .take(20)
    }
}
