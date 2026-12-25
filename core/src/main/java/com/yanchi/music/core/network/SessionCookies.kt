package com.yanchi.music.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * 会话 Cookie 罐：把响应里的 `Set-Cookie` 存下来，下一次同 host 请求原样带回去。
 *
 * 为什么不用 OkHttp 自带的 `CookieJar`：它解析 Cookie 时会走
 * `PublicSuffixDatabase`（判 `example.com` 是不是公共后缀），而那份
 * `PublicSuffixDatabase.list.gz` 在 JVM 单测的 classpath 里读不到，一跑就
 * `Unable to load PublicSuffixDatabase.list resource.` —— 真机没事，单测全废。
 * 这里要的东西只有一件：同 host 的会话连续（5song 的 `secure_guest_token` 是 HttpOnly，
 * 页面正文抠不到）。按 host 原样存取就够，不碰公共后缀那一套。
 *
 * 与 [Http] 的 `CookieInjector` 不冲突：那个管「用户登录态」，只在请求没有 Cookie 头时注入；
 * 这个管「本次会话」，同样不覆盖已有 Cookie 头。
 */
class SessionCookies : Interceptor {

    /** host -> (name -> value)；一个源同时用几个域名的会话也不会串 */
    private val jar = HashMap<String, LinkedHashMap<String, String>>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val host = req.url.host

        val saved = jar[host]
        val outgoing = if (!saved.isNullOrEmpty() && req.header("Cookie") == null) {
            req.newBuilder()
                .header("Cookie", saved.entries.joinToString("; ") { "${it.key}=${it.value}" })
                .build()
        } else {
            req
        }

        val resp = chain.proceed(outgoing)
        resp.headers.forEach { (name, value) ->
            if (!name.equals("Set-Cookie", ignoreCase = true)) return@forEach
            // 只取 `name=value`，属性（Path/Expires/Max-Age/Secure/HttpOnly）一律不解释
            val pair = value.substringBefore(';')
            val cname = pair.substringBefore('=', "").trim()
            val cvalue = pair.substringAfter('=', "").trim()
            if (cname.isEmpty()) return@forEach
            jar.getOrPut(host) { LinkedHashMap() }[cname] = cvalue
        }
        return resp
    }
}
