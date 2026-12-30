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
        // 落库前先按名去重，同名留最后一条（与浏览器行为一致，也是 [CookieJar.parse] 的口径）。
        //
        // 这一步不是洁癖：`CookieManager.getCookie()` 会把**同名但路径不同**的 Cookie 一起吐出来。
        // 抖音就是活例——退出登录时只把 `https://www.douyin.com/` 这一路上的过期掉，
        // `/passport` 下面那条老 `sessionid` 还在，于是抓取时拿到的是一串
        // `sessionid=<旧>; …; sessionid=<新>`。原样存下来、原样拼进 `Cookie` 头发出去，
        // 服务端按第一条取值，拿到的是**上一轮已经过期的会话**，接口就回 20003，
        // 界面上一会儿「已保存」一会儿「没登上」，其实本地存的和发出去的都不是同一个会话。
        val jar = CookieJar.parse(cookie)
        if (jar.isEmpty()) return
        val parts = cookie.split(';').count { it.trim().contains('=') }
        if (parts > jar.size) {
            com.yanchi.music.core.log.YLog.w(
                "auth",
                "$host 登录态去重：$parts 项 -> ${jar.size} 键（同名保留最后一条）",
            )
        }
        val plain = jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        prefs?.edit()?.putString(host, plain)?.apply()
        // 新登录态写进来，Http 那边的 Cookie 缓存立刻作废，别的源下一个请求就用上
        com.yanchi.music.core.network.Http.invalidateCookieCache()
    }

    /**
     * 把响应里的 `Set-Cookie` 并进已存的那条。**这是登录态续期的唯一正路**：
     * 站点在有效期内会重新下发新的会话 Cookie，接住它，登录态就能一直延续；
     * 接不住，本地这份永远是登录那一刻的快照，到期即死。
     *
     * 返回 true = 真的变了并已写盘。
     */
    fun merge(urlOrHost: String, setCookies: List<String>): Boolean {
        if (setCookies.isEmpty()) return false
        val p = prefs ?: return false
        val host = hostOf(urlOrHost)
        // 取的必须是这条 Cookie 实际所在的那个键，否则合并结果会写到另一个域名下、把别的站覆盖掉
        val key = exactKey(host) ?: return false
        val merged = CookieJar.merge(p.getString(key, null), setCookies) ?: return false
        p.edit().putString(key, merged).apply()
        com.yanchi.music.core.network.Http.invalidateCookieCache()
        return true
    }

    /** host 本身有没有一条记录（不走上层/同级域兜底） */
    private fun exactKey(host: String): String? {
        val all = prefs?.all ?: return null
        if (all.containsKey(host)) return host
        val tail2 = host.split('.').takeLast(2).joinToString(".")
        return all.keys.firstOrNull { k ->
            k.isNotBlank() && (host.endsWith(".$k") || (k.contains('.') && k.split('.').takeLast(2).joinToString(".") == tail2))
        }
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
        com.yanchi.music.core.network.Http.invalidateCookieCache()
    }

    /**
     * 退出登录要清的是**整个域族**，不是一条精确键。
     *
     * 之前只 `clear("www.douyin.com")`，而 [cookieFor] 有「同二级域兜底」，
     * 结果 `live.douyin.com` / `douyin.com` 那几条还在，界面照旧显示「凭据已保存」，
     * 点退出等于没点。这里把同一二级域的所有记录一起摘掉。
     */
    fun clearFamily(urlOrHost: String) {
        val p = prefs ?: return
        val host = hostOf(urlOrHost)
        val tail = host.split('.').takeLast(2).joinToString(".")
        val ed = p.edit()
        p.all.keys.forEach { k ->
            val same = k == host ||
                (tail.contains('.') && k.contains('.') && k.split('.').takeLast(2).joinToString(".") == tail)
            if (same) ed.remove(k)
        }
        ed.apply()
        com.yanchi.music.core.network.Http.invalidateCookieCache()
    }

    /** 该域族的 Cookie 键名（不含值）：退出时让 WebView 那边同名 Cookie 也一起过期 */
    fun namesOf(urlOrHost: String): List<String> =
        CookieJar.parse(cookieFor(urlOrHost)).keys.toList()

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
