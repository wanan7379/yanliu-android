package com.yanchi.music.core.bridge

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 身份池：按域名缓一套「能过风控的请求身份」—— Cookie + UA + 站点额外的签名参数。
 *
 * 为什么需要它：`HiddenWeb.grab` 那条路的代价是**每次都要开页面等它自己发请求**
 * （宿主机真 Chrome 实测：DOM 就绪 1.16s、页面发请求 1.54s；手机上 SPA 更慢）。
 * 但风控认的东西大部分不是「这次请求现算」，而是「这台浏览器是谁」——那是一次性的：
 * 拿到之后 30 分钟内原样带上就够了，之后全走 OkHttp 直连。
 *
 * 关键点：**拿身份不需要开页面**。`CookieManager` 是全局单例，App 内登录页登录过之后，
 * 该域名的 Cookie 已经躺在里面了；再并上 `CookieStore`（我们自己存的备份）就是一份完整身份。
 * 只有「站点要求现算签名」时才需要真开页面，那部分由各源自己维护（如抖音 `DySignPool`）。
 *
 * 实测（2026-12-26，宿主机带 App 导出的登录态，非 mock）：
 *  - 抖音 `aweme/v2/web/module/feed/` 裸 POST（**没有** a_bogus、没有 msToken）→ 200 / 2.85MB / 52 条；
 *  - 抖音原来的做法是开页面抓 hook，一次约 19 秒；
 *  - B 站 `wbi/view` 裸打 200 code=0、`search/type` 200 code=0、`nav` isLogin=true。
 *  也就是说：**有登录态时，签名往往不是必需品**，之前被判成「必须签名/必须开页」的结论要重估。
 *  但风控会收紧，所以调用方仍要保留「native → 签名池 → 开页」的降级顺序。
 */
object WebIdentity {

    /** 一套身份的保鲜期。Cookie 本身能活很久，30 分钟是「风控参数别用陈的」的折中 */
    const val TTL_MS = 30 * 60 * 1000L

    class Identity(
        val host: String,
        val cookie: String,
        val ua: String,
        val at: Long,
        /** 站点额外要求随请求带的东西（如某些站要 `x-csrf-token`）；没用到就空 */
        val extra: Map<String, String> = emptyMap(),
    ) {
        fun fresh(now: Long = System.currentTimeMillis()): Boolean = now - at < TTL_MS
        fun header(name: String): String? = extra[name]
    }

    private val pool = ConcurrentHashMap<String, Identity>()

    /** 只取不刷新：过期的当没有 */
    fun get(host: String): Identity? = pool[host]?.takeIf { it.fresh() }

    fun put(host: String, cookie: String, ua: String, extra: Map<String, String> = emptyMap()): Identity {
        val id = Identity(host, cookie, ua, System.currentTimeMillis(), extra)
        pool[host] = id
        return id
    }

    fun invalidate(host: String? = null) {
        if (host == null) pool.clear() else pool.remove(host)
    }

    /**
     * 拿一份身份：[host] 的 Cookie（CookieManager 优先、CookieStore 兜底，取并集）。
     *
     * 不开页面、不发请求，纯读本地；[CookieManager] 要在主线程读才稳。
     * @return 一个 Cookie 都没有时返回 null（意思是「这站没登录态」，别拿空身份去撞风控）
     */
    suspend fun of(host: String, ua: String = HiddenShell.UA_DESKTOP, force: Boolean = false): Identity? {
        if (!force) get(host)?.let { return it }
        val fromWeb = withContext(Dispatchers.Main) { HiddenShell.cookieOf(host) }
        val merged = mergeCookies(fromWeb, CookieStore.cookieFor(host))
        if (merged.isBlank()) return null
        val id = put(host, merged, ua)
        YLog.i("identity", "取到 $host 的身份 ${merged.length} 字符（WebView ${fromWeb.length} + 自存 ${CookieStore.cookieFor(host)?.length ?: 0}）")
        return id
    }

    /**
     * 两份 Cookie 合并：同名以 [primary] 为准（浏览器实际在用的那份更新），
     * [secondary] 里 primary 没有的字段补进来。空值丢弃。
     */
    fun mergeCookies(primary: String?, secondary: String?): String {
        val seen = LinkedHashMap<String, String>()
        fun eat(raw: String?) {
            raw ?: return
            raw.split(';').forEach { part ->
                val kv = part.trim()
                if (kv.isEmpty() || !kv.contains('=')) return@forEach
                val k = kv.substringBefore('=').trim()
                val v = kv.substringAfter('=')
                if (k.isNotEmpty() && !seen.containsKey(k)) seen[k] = v
            }
        }
        eat(primary)
        eat(secondary)
        return seen.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** Cookie 里有没有会话类字段（判定「这份身份算不算登录过」，不猜站点，只看通用名） */
    fun hasSession(cookie: String): Boolean = SESSION_KEYS.any { cookie.contains("$it=") }

    private val SESSION_KEYS = listOf(
        "sessionid", "SESSDATA", "sid_guard", "uid_tt", "bili_jct", "ctoken",
        "accessToken", "token", "auth", "MUSIC_U", "uin", "p_uin",
    )
}
