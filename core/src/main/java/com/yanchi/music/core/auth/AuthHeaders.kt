package com.yanchi.music.core.auth

/**
 * 把「内嵌浏览器登录拿到的 Cookie」与「源自己必须带的固定 Cookie」合成一条。
 *
 * 之前的问题：网易云和 B站在请求里手写死了 `Cookie` 头，[com.yanchi.music.core.network.Http.CookieInjector]
 * 一看已有 Cookie 就不注入了——登录完等于白登。这里统一合成，源不许再手写整条 Cookie。
 */
object AuthHeaders {

    /** 合成 Cookie：登录态里的同名键覆盖 fallback，其余两边都保留 */
    fun cookie(urlOrHost: String, fallback: String = ""): String {
        val login = CookieStore.cookieFor(urlOrHost).orEmpty()
        if (login.isBlank()) return fallback
        if (fallback.isBlank()) return login
        val merged = LinkedHashMap<String, String>()
        fun eat(raw: String) {
            raw.split(';').forEach { part ->
                val t = part.trim()
                if (t.isEmpty()) return@forEach
                val name = t.substringBefore('=').trim()
                if (name.isEmpty()) return@forEach
                merged[name] = t.substringAfter('=', "").trim()
            }
        }
        eat(fallback)
        eat(login) // 登录态后写，同名覆盖
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** 这条 Cookie 串里有没有某个键（源内判断登录有没有生效） */
    fun contains(urlOrHost: String, key: String): Boolean =
        CookieStore.hasKey(urlOrHost, key)

    /** 已登录就返回该键的值，没登录返回 null */
    fun value(urlOrHost: String, key: String): String? {
        val all = CookieStore.cookieFor(urlOrHost) ?: return null
        all.split(';').forEach { part ->
            val t = part.trim()
            if (t.substringBefore('=').trim() == key) return t.substringAfter('=', "").trim()
        }
        return null
    }

    fun loggedIn(urlOrHost: String): Boolean = !CookieStore.cookieFor(urlOrHost).isNullOrBlank()
}
