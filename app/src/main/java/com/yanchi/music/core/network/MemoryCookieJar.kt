package com.yanchi.music.core.network

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * 内存 Cookie 罐：5song 这类站要「先访问详情页拿 guest token，再 POST 下载接口」，
 * 光靠 CookieStore 里那种长期登录态不够，得让同一次取流里的会话 Cookie 跟着走。
 * 只在单个源的取流流程里用，不跨请求共享登录态。
 */
class MemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableMap<String, String>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val bucket = store.getOrPut(url.host) { mutableMapOf() }
        cookies.forEach { bucket[it.name] = it.value }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val bucket = store[url.host] ?: return emptyList()
        return bucket.mapNotNull { (k, v) ->
            runCatching {
                Cookie.Builder().name(k).value(v).domain(url.host).path("/").build()
            }.getOrNull()
        }
    }
}
