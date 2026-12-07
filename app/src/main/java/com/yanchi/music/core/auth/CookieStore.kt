package com.yanchi.music.core.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * 按域名保存登录态 Cookie，来自 App 内嵌 WebView 登录后的 CookieManager。
 *
 * 只存 Cookie（`name=value; name2=value2` 原串），不插手各源自己的请求头逻辑；
 * 源需要时调 [cookieFor] 拼进 headers。
 */
object CookieStore {

    private const val PREFS = "yanting_cookies"

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                }
            }
        }
    }

    /** 规范化域名：只留 host，去掉协议、端口、路径 */
    private fun hostOf(urlOrHost: String): String {
        val s = urlOrHost.trim()
        val noScheme = s.substringAfter("://", s)
        return noScheme.substringBefore('/').substringBefore('#').substringBefore('?').lowercase()
    }

    fun put(urlOrHost: String, cookie: String) {
        val host = hostOf(urlOrHost)
        if (host.isBlank() || cookie.isBlank()) return
        prefs?.edit()?.putString(host, cookie)?.apply()
    }

    fun cookieFor(urlOrHost: String): String? {
        val host = hostOf(urlOrHost)
        val exact = prefs?.getString(host, null)
        if (exact != null) return exact
        // 退一步按主域名匹配（例如 h5.nf.migu.cn 落在 music.migu.cn 的登录态上）
        val root = host.substringAfter('.', "")
        return prefs?.all?.entries
            ?.firstOrNull { (k, _) -> k.isNotBlank() && (host.endsWith(".$k") || (root.isNotBlank() && k.startsWith(root))) }
            ?.value as? String
    }

    fun hasKey(urlOrHost: String, key: String): Boolean =
        cookieFor(urlOrHost)?.split(';')?.any { it.trim().substringBefore('=').trim() == key } == true

    fun clear(urlOrHost: String) {
        prefs?.edit()?.remove(hostOf(urlOrHost))?.apply()
    }

    fun clearAll() {
        prefs?.edit()?.clear()?.apply()
    }

    /** 已登录域名列表，给「音源中心」展示用 */
    fun loggedHosts(): List<String> =
        prefs?.all?.keys?.map { it }?.sorted() ?: emptyList()
}
