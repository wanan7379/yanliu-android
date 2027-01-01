package com.yanchi.music.core.bridge

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 脚本里 `__vgFetch(url, opts)` 的请求描述。
 *
 * 为什么脚本需要一个原生 HTTP 出口：脚本跑在站点页面的 origin 里，`fetch` 受同源策略约束。
 * 实测斗鱼的 `m.douyu.com/api/cate/list`、`www.douyu.com/japi/...` 都不回
 * `Access-Control-Allow-Origin`，从别的 host 的页面 `fetch` 直接被浏览器按 CORS 拦掉；
 * 而声明式/脚本要的那些接口**恰好分布在好几个 host 上**。原生出口不吃 CORS，
 * 还能带自定义头（Referer / UA）与 POST body。
 *
 * 这里只做**解析与校验**（纯 JVM，可单测）：真正发请求在 `JsRunner` 里。
 */
data class JsHttpReq(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
    val timeoutMs: Long = DEFAULT_TIMEOUT,
) {

    val isPost: Boolean get() = method.equals("POST", ignoreCase = true)

    companion object {
        const val DEFAULT_TIMEOUT = 20_000L
        const val MAX_TIMEOUT = 60_000L

        /** 只放行 http(s)：脚本是外置的，不能借这个出口读 `file://` */
        private val OK_SCHEME = Regex("""^https?://""", RegexOption.IGNORE_CASE)

        /** 头名里出现控制字符或冒号就不收（能拼出 CRLF 注入的那种） */
        private val BAD_HEAD = Regex("""[\r\n:\u0000]""")

        /**
         * @param reqJson 脚本给的 `{method, headers, body, timeoutMs}`，可以是 null / 空串 / `{}`
         * @throws IllegalArgumentException url 不是 http(s) 或不是合法 URL
         */
        fun of(url: String, reqJson: String?): JsHttpReq {
            val u = url.trim()
            require(OK_SCHEME.containsMatchIn(u)) { "只允许 http(s)：${u.take(80)}" }
            require(runCatching { java.net.URL(u) }.isSuccess) { "URL 不合法：${u.take(120)}" }
            val o = reqJson?.trim()?.takeIf { it.startsWith("{") }?.let {
                runCatching { AppJson.parseToJsonElement(it).jsonObject }.getOrNull()
            } ?: JsonObject(emptyMap())

            val method = (o["method"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase())
                ?.takeIf { it.isNotEmpty() } ?: "GET"
            val body = o["body"]?.let { el ->
                (el as? JsonPrimitive)?.contentOrNull.orEmpty()
            }.orEmpty()
            val headers = (o["headers"] as? JsonObject).orEmpty()
                .mapNotNull { (k, v) ->
                    val name = k.trim()
                    val value = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (name.isEmpty() || BAD_HEAD.containsMatchIn(name) || value.isEmpty()) null
                    else name to value
                }
                .toMap()
            val timeout = (o["timeoutMs"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TIMEOUT)
                .coerceIn(1_000L, MAX_TIMEOUT)
            return JsHttpReq(url = u, method = method, headers = headers, body = body, timeoutMs = timeout)
        }
    }
}
