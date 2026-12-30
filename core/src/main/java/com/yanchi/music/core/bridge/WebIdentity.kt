package com.yanchi.music.core.bridge

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 身份池：按域名缓一套「能过风控的请求身份」—— Cookie + UA + 站点额外签名参数。
 *
 * 风控认的多数不是「这次请求现算」，而是「这台浏览器是谁」，拿到后 [TTL_MS] 内原样带上即可。
 * 拿身份不需要开页面：`CookieManager` 是全局单例，登录过的 Cookie 已经躺在里面，
 * 并上 [CookieStore] 的备份就是完整身份。只有站点要求现算签名时才真开页面（抖音那条由源自己维护）。
 *
 * 实测抖音 `module/feed` 裸 POST（无 a_bogus、无 msToken）也能 200，所以调用方保留
 * 「native → 签名池 → 开页」的降级顺序即可。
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
     * 不开页面、不发请求；[CookieManager] 要在主线程读才稳。
     * @return 一个 Cookie 都没有时返回 null（这站没登录态，别拿空身份去撞风控）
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
