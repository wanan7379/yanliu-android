package com.yanchi.music.core.auth

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 把响应里的 `Set-Cookie` 合并进一条 `a=1; b=2` 串。
 *
 * 为什么要有它：站点给登录态续期的方式**只有一种**——服务端在响应里下发一条新的
 * `Set-Cookie`（抖音的 `sid_guard` 是 `hash|到期秒|有效期`，B站 SESSDATA 到期前访问会刷）。
 * 以前本地这份 Cookie 串是「登录那一刻的快照」，之后再也不变，所以抖音 6 小时、
 * 有些站 30 天后一定是「登录过期」，而页面里明明是登着的。
 *
 * 纯函数、不碰 SharedPreferences：这样能直接被单测拿真实响应头断言。
 */
object CookieJar {

    /** `a=1; b=2` → 有序表；同名后者覆盖前者，与浏览器行为一致 */
    fun parse(raw: String?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (raw.isNullOrBlank()) return out
        raw.split(';').forEach { part ->
            val t = part.trim()
            if (t.isEmpty()) return@forEach
            val name = t.substringBefore('=').trim()
            if (name.isEmpty()) return@forEach
            out[name] = t.substringAfter('=', "").trim()
        }
        return out
    }

    /**
     * 合并。返回 `null` 表示**没有任何变化**（调用方据此避免无谓写盘）。
     *
     * 删除规则只认站点自己说的话：`Max-Age<=0`，或 `Expires` 早于现在。
     * 值里带 `,` 的（`Expires=Wed, 30 Dec 2026 …`）也是这样被认出来的——
     * 按分号切开后第一段是 `name=value`，属性在后面的段里。
     */
    fun merge(raw: String?, setCookies: List<String>, now: Long = System.currentTimeMillis()): String? {
        if (setCookies.isEmpty()) return null
        val jar = parse(raw)
        var changed = false
        for (line in setCookies) {
            val pair = line.substringBefore(';').trim()
            if (pair.isEmpty() || !pair.contains('=')) continue
            val name = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (name.isEmpty()) continue
            val attrs = line.split(';').drop(1).map { it.trim() }
            val maxAge = attrs.firstOrNull { it.startsWith("max-age=", true) }
                ?.substringAfter('=')?.trim()?.toLongOrNull()
            val expires = attrs.firstOrNull { it.startsWith("expires=", true) }
                ?.substringAfter('=')?.trim()?.let { rfc1123(it) }
            val dead = (maxAge != null && maxAge <= 0) || (expires != null && expires <= now)
            if (dead) {
                if (jar.remove(name) != null) changed = true
                continue
            }
            if (value.isEmpty()) continue
            if (jar[name] != value) {
                jar[name] = value
                changed = true
            }
        }
        if (!changed) return null
        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** `Wed, 30 Dec 2026 18:15:09 GMT` → 毫秒；认不出就 null（认不出不乱删） */
    private fun rfc1123(s: String): Long? = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(s)?.time
    }.getOrNull()
}
