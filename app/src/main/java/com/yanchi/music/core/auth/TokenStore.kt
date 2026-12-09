package com.yanchi.music.core.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * 登录态里「不是 Cookie」的那部分。
 *
 * 实测各源要的东西分三类：
 *  - Cookie（Deezer arl、SoundCloud oauth_token、抖音 sessionid）→ CookieStore
 *  - localStorage / sessionStorage 里的 token（Qobuz user_auth_token、Suno auth_token、TIDAL session）
 *  - 请求头里的 Authorization / x-auth-token（千千 access_token、部分站点 Bearer）
 * 这个类收第 2、3 类，按源 id 分组存 JSON 串，源实现自己取。
 */
object TokenStore {
    private const val PREFS = "yanting_tokens"
    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) synchronized(this) {
            if (prefs == null) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    /** key 形如 "qobuz#localStorage#user_auth_token" / "qianqian#header#authorization" */
    fun put(sourceId: String, kind: String, name: String, value: String) {
        if (value.isBlank()) return
        prefs?.edit()?.putString("$sourceId#$kind#$name", value)?.apply()
    }

    fun get(sourceId: String, kind: String, name: String): String? =
        prefs?.getString("$sourceId#$kind#$name", null)

    /** 拿某个源登录后捡到的全部条目，给音源中心展示 */
    fun entriesOf(sourceId: String): Map<String, String> =
        prefs?.all?.filterKeys { it.startsWith("$sourceId#") }
            ?.mapValues { it.value as? String ?: "" } ?: emptyMap()

    fun has(sourceId: String): Boolean = entriesOf(sourceId).isNotEmpty()

    /** 全部条目（key 形如 sourceId#kind#name），导出登录态时整包带走 */
    fun allEntries(): Map<String, String> =
        prefs?.all?.mapValues { it.value as? String ?: "" } ?: emptyMap()

    /** 从导出的 key 还原成一条：按第一个 # 和第二个 # 拆成三段 */
    fun putByKey(key: String, value: String): Boolean {
        val parts = key.split('#', limit = 3)
        if (parts.size < 3) return false
        put(parts[0], parts[1], parts[2], value)
        return true
    }

    fun clear(sourceId: String) {
        val all = prefs?.all ?: return
        val ed = prefs!!.edit()
        all.keys.filter { it.startsWith("$sourceId#") }.forEach { ed.remove(it) }
        ed.apply()
    }
}
