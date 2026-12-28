package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.sync.Mutex
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * 抖音签名的池子 + 原生复放。
 *
 * 原理（2026-12-15 宿主机 curl 实测）：页面自己发出的那条 URL 可以被 OkHttp **原样复放**
 * （同 cookie、同 UA、同 Referer），复放结果和浏览器里一模一样 —— 而且它只绑 path 和部分参数，
 * `cursor` / `count` 改了照样过。所以一次开页截到的 URL，30 分钟内能反复用。
 *
 * 四个接口的宽松度不一样，池 key 才分成这么几种：
 *  - `comment/list`：a_bogus 谁的都行、msToken 可以没有 → 全局一份；
 *  - `module/feed`：吃 comment 的签名照样 200 → 零开页；
 *  - `user/profile/other`：a_bogus 必须自己那条、msToken 必须有 → 每人一份；
 *  - `aweme/post`：a_bogus 绑整条 query，改一个字 403 Argus → 每页一份（`post:<secUid>:<cursor>`）。
 */
object DySignPool {

    /** 统一 30 分钟（一处改，全链路跟着变） */
    const val TTL_MS = 30 * 60 * 1000L

    /** 一条截到的签名 URL + 它的方法（feed 是 POST，其余 GET） */
    class Sign(val url: String, val method: String, val at: Long)

    private val signs = ConcurrentHashMap<String, Sign>()

    /** 30 分钟内可用的签名（[key] 是 URL 片段，如 `comment/list`；过期或没有返回 null） */
    fun get(key: String): Sign? = signs[key]?.let {
        if (System.currentTimeMillis() - it.at < TTL_MS) it else null
    }

    /**
     * 池里任意一条还没过期的签名（不挑 key）。
     *
     * 给 `comment/list` 的「借签」兜底用：实测它的 a_bogus 不绑 aweme_id、不绑 cursor/count、
     * 换别的接口的 a_bogus 照样 200 —— 也就是说页面上任何一条带 a_bogus 的请求都能签它。
     * 所以当页面偏偏不弹 comment/list 时，不必干等，借一条别处的签名重拼 URL 就行。
     */
    fun anySign(): Pair<String, Sign>? {
        val now = System.currentTimeMillis()
        return signs.entries.asSequence()
            .map { it.key to it.value }
            .filter { now - it.second.at < TTL_MS }
            .maxByOrNull { it.second.at }
    }

    /** 池里现在有哪些 key、各自多久前截的（只用于日志） */
    fun keys(): String {
        val now = System.currentTimeMillis()
        return signs.entries.joinToString(" ") { "${it.key}(${(now - it.value.at) / 1000}s)" }.ifBlank { "空" }
    }

    fun put(key: String, url: String, method: String) {
        signs[key] = Sign(url, method, System.currentTimeMillis())
    }

    /**
     * 抖音所有开页任务共用一把闸：同一时刻只开一个 WebView。
     * 并发开就是几个页面抢同一份网络和 CPU，实测比排队还慢。
     */
    val gate = Mutex()

    /** 排队人数，只用来打日志 */
    @Volatile
    var waiting = 0

    /** POST 复放必须带的头：缺 Origin / Content-Type 会被判 blocked（实测只回 7 字节） */
    private val POST_HEADERS = mapOf(
        "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
        "Origin" to "https://www.douyin.com",
    )

    /** 一条抖音请求的原生复放：GET 原样；POST 补头 + 空 body */
    suspend fun replay(
        url: String,
        method: String = "GET",
        ua: String = Http.UA,
        cookie: String = "",
        referer: String = "https://www.douyin.com/",
    ): String? = runCatching {
        Http.call(
            url,
            headers = buildMap {
                put("User-Agent", ua)
                if (cookie.isNotBlank()) put("Cookie", cookie)
                put("Referer", referer)
                put("Accept", "application/json, text/plain, */*")
                if (method.equals("POST", true)) POST_HEADERS.forEach { (k, v) -> put(k, v) }
            },
            body = if (method.equals("POST", true)) {
                "".toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())
            } else {
                null
            },
            raw = true,
        ) { resp -> if (resp.isSuccessful) resp.body.string() else null }
    }.getOrNull()

    /** 仅当拿到的是「像样的 JSON」才入池，避免把风控回包存成签名 */
    fun ok(body: String?): Boolean =
        !body.isNullOrBlank() && body.length > 300 && !body.startsWith("{\"status_code\":5")

    fun logPool(what: String) {
        YLog.i("douyin", "$what → 已存签名池（${signs.size} 条在池）")
    }
}
