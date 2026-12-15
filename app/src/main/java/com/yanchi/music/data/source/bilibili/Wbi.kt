package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.log.YLog
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * B 站 wbi 签名（空间页那几个接口的硬门槛）。
 *
 * 为什么要自己实现：`x/space/wbi/acc/info`、`x/space/wbi/arc/search` 不带 `w_rid` + `wts`
 * 一律 -403 或 412。签名规则本身就三件事：
 * 1. `x/web-interface/nav` 里拿两张图的文件名（`img_url` / `sub_url`），按固定换位表取 32 位 → mixinKey；
 * 2. 参数按 key 排序、值去掉 `!'()*`、URL 编码拼 query；
 * 3. `w_rid = md5(query + mixinKey)`，再把 `wts`（秒级时间戳）一起带上。
 *
 * key 每天换一次，缓存 30 分钟；失败就下次重新取，不搞「取一次用到死」。
 * 不引第三方库：这套东西 60 行，引库反而要跟着版本改。
 */
internal object Wbi {

    private val TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    )

    @Volatile private var mixinKey: String? = null
    @Volatile private var keyAt = 0L
    private const val KEY_TTL_MS = 30L * 60 * 1000

    /**
     * 取（或复用）mixin key。
     * 实测 `x/web-interface/nav` 免登录也回 `wbi_img`（code=0），所以不需要登录态。
     */
    suspend fun key(headers: Map<String, String>): String? {
        val now = System.currentTimeMillis()
        mixinKey?.let { if (now - keyAt < KEY_TTL_MS) return it }
        val root = runCatching {
            Http.call("https://api.bilibili.com/x/web-interface/nav", headers, raw = true) { resp ->
                AppJson.parseToJsonElement(resp.body.string()).jsonObject
            }
        }.getOrNull() ?: return mixinKey
        // 注意：nav 未登录时回 **code=-101（账号未登录）但 data 里照样有 wbi_img**。
        // 之前在这里 code!=0 就直接 return，结果 key 永远是 null、签名全是"裸"的，
        // 空间接口就一路 -403 / 412 —— 0.18.7 在模拟器上就是这么翻车的。
        // 所以这里不看 code，只看 data 里那两张图在不在。
        val img = root["data"]?.jsonObject?.get("wbi_img")?.jsonObject
        if (img == null) {
            YLog.w("wbi", "nav code=${root["code"]} 且 data 里没有 wbi_img —— 签名会失败")
            return mixinKey
        }
        val imgKey = img?.get("img_url")?.jsonPrimitive?.contentOrNull?.substringAfterLast('/')?.substringBefore('.')
        val subKey = img?.get("sub_url")?.jsonPrimitive?.contentOrNull?.substringAfterLast('/')?.substringBefore('.')
        if (imgKey.isNullOrBlank() || subKey.isNullOrBlank()) {
            YLog.w("wbi", "nav 里没有 wbi_img：img=${img?.get("img_url")} sub=${img?.get("sub_url")}")
            return mixinKey
        }
        val raw = imgKey + subKey
        val k = buildString(32) { for (i in 0 until 32) append(raw[TAB[i]]) }
        mixinKey = k
        keyAt = now
        return k
    }

    /**
     * 给 [params] 加上 `wts` 与 `w_rid`，返回完整 query（不含 `?`）。
     * 失败（没有 key）时退回不带签名的 query —— 让调用方拿到真实的 -403，而不是编一个假请求。
     */
    fun sign(params: Map<String, String>, key: String?): String {
        val q = LinkedHashMap<String, String>()
        params.forEach { (k, v) ->
            q[k] = v.filter { it != '!' && it != '\'' && it != '(' && it != ')' && it != '*' }
        }
        q["wts"] = (System.currentTimeMillis() / 1000).toString()
        val sorted = q.entries.sortedBy { it.key }
        val query = sorted.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        if (key.isNullOrBlank()) return query
        val sign = md5(query + key)
        return "$query&w_rid=$sign"
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        for (b in d) sb.append("%02x".format(b.toInt() and 0xFF))
        return sb.toString()
    }

    /** 拼 URL 的小工具：参数已经在 [sign] 里编码过了，这里只拼前缀 */
    fun url(path: String, signedQuery: String): String = "https://api.bilibili.com$path?$signedQuery"
}
