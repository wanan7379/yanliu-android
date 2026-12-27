package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * B 站空间接口真正要的那套「浏览器身份」：buvid3 + buvid4。
 *
 * 0.18.7 实测（2026-12-15）：只带 `buvid3`（还是自己拼的 `UUIDinfoc`）时，
 * `x/space/wbi/acc/info` 直接 **-352 风控校验失败**，`arc/search` 直接 HTTP **412**。
 * 换成 `x/frontend/finger/spi` 下发的真 `b_3` / `b_4` 后，同样参数两条都 **code=0**。
 * 所以这两个值不是可选的，必须真的去要。
 *
 * 为什么缓存：spi 一天发一次就够了，每条请求都去要会被风控当扫描；缓存 6 小时。
 */
internal object Buvid {

    @Volatile private var b3: String? = null
    @Volatile private var b4: String? = null
    @Volatile private var at = 0L
    private const val TTL_MS = 6L * 3600 * 1000

    /**
     * `buvid_fp`：32 位十六进制的浏览器指纹串。
     *
     * 2026-12-28 单变量实测（宿主机 Chromium 138，同 URL / 同 w_rid / 同 UA / 同 Referer）：
     *
     * | Cookie | 结果 |
     * |---|---|
     * | `buvid3` + `buvid4` + `b_nut`（原来就这些） | **HTTP 412**（WAF 的 HTML 风控页） |
     * | 上面再加一条 `buvid_fp=<随机 32 hex>` | **200 / code=0 / vlist=20** |
     *
     * → 412 的判据是「**有没有 `buvid_fp`**」，不是参数、不是签名、不是 Referer。
     * 值本身不校验内容（随手 random 的 32 hex 也过，只有 `buvid3/4` 是假的才会拦），
     * 所以这里进程内固定生成一个就够 —— 不做持久化，重启换一个也不影响。
     */
    private val fpLazy: String by lazy {
        java.util.UUID.randomUUID().toString().replace("-", "")
    }

    /** 拼 Cookie 用；永远非空 */
    fun fp(): String = fpLazy

    /** 已取到且还没过期的真身份（同步读，拼请求头时用）；没有就 null */
    fun current(): Pair<String, String>? {
        val c3 = b3 ?: return null
        val c4 = b4 ?: return null
        return if (System.currentTimeMillis() - at < TTL_MS) c3 to c4 else null
    }

    /**
     * 被判风控（403/412/418/429）时调用：**丢掉时间戳**，下一次 [finger] 会重新去 spi 要。
     * spaid 那条 `x/frontend/finger/spi` 在 HostGate 里是身份类请求，不进冷却，
     * 所以这里不会像 0.18.11 之前那样「风控→spi 也被锁→永久 buvid=null」。
     * 旧值不清空：新的一次要是也失败，至少还能拿旧 buvid 顶一次。
     */
    fun onRisk() {
        if (at > 0L) YLog.w("bilibili", "被风控，丢弃 buvid 有效期，下次重新取（旧值保留兜底）")
        at = 0L
    }

    /** 返回 (buvid3, buvid4)，拿不到就返回 null（调用方如实报失败，不编） */
    suspend fun finger(headers: Map<String, String>): Pair<String, String>? {
        val now = System.currentTimeMillis()
        val c3 = b3
        val c4 = b4
        if (c3 != null && c4 != null && now - at < TTL_MS) return c3 to c4
        val root = runCatching {
            Http.call("https://api.bilibili.com/x/frontend/finger/spi", headers, raw = true) { resp ->
                AppJson.parseToJsonElement(resp.body.string()).jsonObject
            }
        }.getOrNull()
        if (root == null) {
            YLog.w("bilibili", "spi 请求失败，buvid 用缓存 ${c3?.take(8)}")
            return if (c3 != null && c4 != null) c3 to c4 else null
        }
        if (root["code"]?.jsonPrimitive?.intOrNull != 0) {
            YLog.w("bilibili", "spi code=${root["code"]} msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return if (c3 != null && c4 != null) c3 to c4 else null
        }
        val d = root["data"]?.jsonObject
        val n3 = d?.get("b_3")?.jsonPrimitive?.contentOrNull
        val n4 = d?.get("b_4")?.jsonPrimitive?.contentOrNull
        if (n3.isNullOrBlank() || n4.isNullOrBlank()) {
            YLog.w("bilibili", "spi 里没有 b_3/b_4")
            return if (c3 != null && c4 != null) c3 to c4 else null
        }
        b3 = n3
        b4 = n4
        at = now
        YLog.i("bilibili", "buvid3/buvid4 已取到（${n3.take(8)}… / ${n4.take(8)}…）")
        return n3 to n4
    }
}
