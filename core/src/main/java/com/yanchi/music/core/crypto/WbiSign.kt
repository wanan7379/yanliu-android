package com.yanchi.music.core.crypto

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * B 站 wbi 签名。
 *
 * 从 `bilibili/Wbi.kt` 提到 core：手写源和声明式配置的 `sign.kind = "wbi"` 必须用**同一份**实现，
 * 两份拷贝迟早会有一份跟不上 key 规则的变化，而签名算错的症状只是「0 条 / 412」，很难查。
 *
 * 规则三件事（2026-12-26 用真实 nav 回包验过，见 [SELF_TEST_RAW] / [SELF_TEST_MIXIN]）：
 * 1. `x/web-interface/nav` 取 `data.wbi_img.img_url` / `sub_url` 的文件名，拼成 64 位，
 *    按 [TAB] 取前 32 位 → mixinKey；
 * 2. 参数值去掉 `!'()*`、按 key 排序、URL 编码拼 query；
 * 3. `w_rid = md5(query + mixinKey)`，`wts`（秒级时间戳）一并带上。
 *
 * **能力边界（实测，别当它能包打天下）**：w_rid 只是 B 站空间/详情类接口的第一重门。
 * 2026-12-26 在本机实测：`x/space/wbi/arc/search` 裸打 412 → 补 w_rid 后变 **code -352（风控）**，
 * 再补上 `spi` 下发的 buvid3/buvid4 仍是 -352。也就是说 -352 那层要的是浏览器指纹 cookie
 * （`_uuid` / `b_lsid` / `buvid_fp` 这类前端 JS 生成的），不是签名能解决的。
 * 真机上 `Buvid` 拿到的 b_3/b_4 曾被接受（0.18.7 记录），所以这层依赖出口身份，不能在本机断言。
 */
object WbiSign {

    /** 固定换位表（64 项）。B 站前端 `getMixinKey` 用的就是这张。 */
    private val TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    )

    private const val NAV = "https://api.bilibili.com/x/web-interface/nav"
    private const val KEY_TTL_MS = 30L * 60 * 1000

    /** 真实 nav 抓到的一对图名（2026-12-26），作离线单测向量 */
    const val SELF_TEST_RAW = "7cd084941338484aae1ad9425b84077c4932caff0ff746eab6f01bf08b70ac45"
    const val SELF_TEST_MIXIN = "ea1db124af3c7062474693fa704f4ff8"

    @Volatile private var cached: String? = null
    @Volatile private var cachedAt = 0L

    /** 64 位原串 → 32 位 mixinKey。纯函数，单测直接调。 */
    fun mixin(raw: String): String {
        if (raw.length < 64) return ""
        return buildString(32) { for (i in 0 until 32) append(raw[TAB[i]]) }
    }

    /**
     * 从 nav 返回体里挑出 mixinKey；没有 `wbi_img` 就 null。
     *
     * **不看 `code`**：未登录时 nav 回 `code=-101` 但 `data.wbi_img` 照样在。
     * 0.18.7 在模拟器上按 code 判失败，结果 key 永远 null、签名全裸、空间接口一路 -403。
     */
    fun mixinFromNav(json: String): String? {
        val root = runCatching { AppJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val img = root["data"]?.jsonObject?.get("wbi_img")?.jsonObject ?: return null
        val imgKey = img["img_url"]?.jsonPrimitive?.contentOrNull
            ?.substringAfterLast('/')?.substringBefore('.')
        val subKey = img["sub_url"]?.jsonPrimitive?.contentOrNull
            ?.substringAfterLast('/')?.substringBefore('.')
        if (imgKey.isNullOrBlank() || subKey.isNullOrBlank()) return null
        val k = mixin(imgKey + subKey)
        return k.takeIf { it.length == 32 }
    }

    /**
     * 给 [params] 补上 `wts` / `w_rid`，返回完整 query（不含 `?`）。
     *
     * [wtsSec] 只为单测固定时间戳用；线上别传。
     * [key] 为空时退回不带签名的 query —— 让调用方拿到服务器真实的 412 / -403，而不是编一个假请求。
     */
    fun signQuery(
        params: Map<String, String>,
        key: String?,
        wtsSec: Long = System.currentTimeMillis() / 1000,
    ): String {
        val q = LinkedHashMap<String, String>()
        params.forEach { (k, v) -> q[k] = v.filter { it != '!' && it != '\'' && it != '(' && it != ')' && it != '*' } }
        q["wts"] = wtsSec.toString()
        val query = q.entries.sortedBy { it.key }.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        if (key.isNullOrBlank()) return query
        return "$query&w_rid=${md5(query + key)}"
    }

    /**
     * 取（或复用）mixinKey。nav 免登录也能拿到 key，所以不要求登录态。
     * [headers] 建议带 UA + `Referer: https://www.bilibili.com/`。
     */
    suspend fun key(headers: Map<String, String>): String? {
        val now = System.currentTimeMillis()
        cached?.let { if (now - cachedAt < KEY_TTL_MS) return it }
        val body = runCatching {
            Http.call(NAV, headers, raw = true) { resp -> resp.body.string() }
        }.getOrNull() ?: run {
            YLog.w("wbi", "nav 请求失败，沿用旧 key=${cached?.take(8)}")
            return cached
        }
        val k = mixinFromNav(body)
        if (k == null) {
            YLog.w("wbi", "nav 回包里没有可用的 wbi_img（body ${body.length} B），签名会失败")
            return cached
        }
        cached = k
        cachedAt = now
        return k
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return buildString(d.size * 2) { for (b in d) append("%02x".format(b.toInt() and 0xFF)) }
    }
}
