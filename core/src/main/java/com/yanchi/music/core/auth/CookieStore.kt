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
        // 新登录态写进来，Http 那边的 Cookie 缓存立刻作废，别的源下一个请求就用上
        com.yanchi.music.core.network.Http.invalidateCookieCache()
    }

    fun cookieFor(urlOrHost: String): String? {
        val host = hostOf(urlOrHost)
        val exact = prefs?.getString(host, null)
        if (exact != null) return exact
        // 退一步按主域名匹配（例如 h5.nf.migu.cn 落在 music.migu.cn 的登录态上）
        val root = host.substringAfter('.', "")
        val candidates = prefs?.all?.entries ?: return null
        candidates.firstOrNull { (k, _) -> k.isNotBlank() && (host.endsWith(".$k") || (root.isNotBlank() && k.startsWith(root))) }
            ?.let { return it.value as? String }
        // 再退一步：同一二级域共享。夸克登录页在 pan.quark.cn，解析接口在 drive-pc.quark.cn，
        // 两个子域不是包含关系，只共享 "quark.cn"，得靠这条兜住
        val tail2 = host.split('.').takeLast(2).joinToString(".")
        if (tail2.contains('.')) {
            candidates.firstOrNull { (k, _) ->
                k.isNotBlank() && k.split('.').takeLast(2).joinToString(".") == tail2
            }?.let { return it.value as? String }
        }
        return null
    }

    /**
     * 某个 Cookie 名是否存在。key 以 `*` 结尾时按前缀匹配——
     * Laravel 的 remember cookie 叫 `remember_web_<站点 hash>`，hash 是站点 APP_KEY 算出来的，
     * 站点一换就变，写死会把好好的登录态判成未登录。
     */
    fun hasKey(urlOrHost: String, key: String): Boolean {
        val raw = cookieFor(urlOrHost) ?: return false
        val names = raw.split(';').map { it.trim().substringBefore('=').trim() }
        return if (key.endsWith("*")) {
            val prefix = key.removeSuffix("*")
            names.any { it.startsWith(prefix) }
        } else {
            names.any { it == key }
        }
    }

    fun clear(urlOrHost: String) {
        prefs?.edit()?.remove(hostOf(urlOrHost))?.apply()
    }

    fun clearAll() {
        prefs?.edit()?.clear()?.apply()
    }

    /** 已登录域名列表，给「内容源」展示用 */
    fun loggedHosts(): List<String> =
        prefs?.all?.keys?.map { it }?.sorted() ?: emptyList()

    /** 全部域名与 Cookie 原文，导出登录态用 */
    fun allEntries(): Map<String, String> =
        prefs?.all?.mapValues { it.value as? String ?: "" } ?: emptyMap()
}
