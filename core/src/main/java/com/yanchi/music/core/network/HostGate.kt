package com.yanchi.music.core.network

import com.yanchi.music.core.log.YLog
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 按域名限速 + 被风控后按「接口族」冷却。
 *
 * 一轮搜索会向 26 个源并发请求，取流失败还会拿「歌名+歌手」挨个源重搜；
 * 用户连点下一首时同一站点几秒内被打十几次，B站 412、网易云 -462、荔枝 403 就是这么触发的。
 *
 * 冷却粒度**不是整域名**而是「host + 接口族」：一个 412 锁掉整个 `api.bilibili.com` 会把
 * 取 buvid 的 `x/frontend/finger/spi` 一起挡，buvid 拿不到又更容易 412，自锁到 10 分钟。
 * 身份类请求（[IDENTITY_PATH]）只排队不限速不进冷却——它是解 412 的钥匙。
 *
 * 规则：
 * - 同一域名两次请求之间至少间隔（B 站更慢，见 [slowIntervalMs]），第一次不等待；
 * - 收到 403/412/418/429 让「该域名的这一族接口」进入冷却：20s 起，连续踩到就翻倍，最长 10 分钟；
 * - 冷却期内该族请求直接失败（当成风控失败往上抛），不再打站点；
 * - 2xx/3xx 一次就把那一族的 strike 清零（冷却期内的成功不算，见 [note]）；
 * - 命中风控码时额外发一次 [RiskSignal]，给上层做自愈（B 站那边是丢掉 buvid 缓存重取）。
 *
 * 放在 OkHttp 拦截器里：源层几十个实现各自手写 Request，逐个加限速一定会漏。
 * 播放音频不走这里（ExoPlayer 用 media3 的 HttpDataSource），所以限速不拖慢听歌。
 */
object HostGate {

    /**
     * 同域名最小间隔，默认 80ms ≈ 12.5 次/秒（原 120ms ≈ 8 次/秒）。
     * 运行时可改：设置页 → 网络节奏；真被限流时先调大这里，而不是去改各个源。
     */
    @Volatile
    var baseIntervalMs: Long = GatePrefs.DEFAULT_INTERVAL_MS.toLong()

    /** 已知风控敏感的站点（B 站 web 接口）单独放慢，默认 240ms（原 300ms） */
    @Volatile
    var slowIntervalMs: Long = GatePrefs.DEFAULT_SLOW_INTERVAL_MS.toLong()

    private const val SLOW_HOST = "api.bilibili.com"

    private const val BASE_COOLDOWN_MS = 20_000L
    private const val MAX_COOLDOWN_MS = 10 * 60_000L

    /** 这几条是「身份」请求：只限速，不进冷却判定 */
    private const val IDENTITY_PATH = "/x/frontend/finger/"

    /** 限速桶：按 host（整体节奏） */
    private class Bucket {
        var lastAt: Long = 0
    }

    /** 冷却桶：按 host|接口族 */
    private class Cool {
        var strikes: Int = 0
        var until: Long = 0
    }

    private val pace = ConcurrentHashMap<String, Bucket>()
    private val cools = ConcurrentHashMap<String, Cool>()

    private fun intervalOf(host: String): Long =
        if (host == SLOW_HOST) slowIntervalMs else baseIntervalMs

    /**
     * 接口族：路径前三段。`/x/web-interface/search/type` -> `x/web-interface/search`。
     * 只取到第二段的话，一次搜索 412 会把同前缀的排行榜（视频流首屏）一起锁掉。
     */
    private fun familyOf(path: String): String {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        return when {
            parts.size >= 3 && parts[0] == "x" -> "x/${parts[1]}/${parts[2]}"
            parts.size >= 2 && parts[0] == "x" -> "x/${parts[1]}"
            // 非 B 站取前两段：只取第一段会把荔枝的 /vodapi/search 与 /vodapi/voice/info
            // 归成同一族，取流一次 403 就把搜索一起锁 20s（荔枝本来就分接口风控）
            parts.size >= 2 -> "${parts[0]}/${parts[1]}"
            parts.isNotEmpty() -> parts[0]
            else -> ""
        }
    }

    private fun keyOf(url: String): Pair<String, String> {
        val u = runCatching { java.net.URI(url) }.getOrNull()
        val host = u?.host.orEmpty()
        val fam = familyOf(u?.path.orEmpty())
        return host to "$host|$fam"
    }

    /** 该地址所在的接口族是否还在冷却（给上层跳过它用，避免白跑一趟再报错） */
    fun cooling(url: String): Boolean {
        val (_, key) = keyOf(url)
        val c = cools[key] ?: return false
        return synchronized(c) { c.until > System.currentTimeMillis() }
    }

    /**
     * 该地址所在的接口族还剩多少毫秒冷却（0 = 没在冷却）。
     *
     * 给「B 站风控中，N 秒后自动重试」这类界面用：UI 不该去解析异常字符串里的「还剩 18s」，
     * 也不该在冷却期盲目重试（一重试就再记一次 strike，冷却翻倍到 40s）。
     */
    fun remainMs(url: String): Long {
        val (_, key) = keyOf(url)
        val c = cools[key] ?: return 0L
        val left = synchronized(c) { c.until - System.currentTimeMillis() }
        return left.coerceAtLeast(0L)
    }

    /** 从 URL 拿域名，给「跳过冷却中的源」这类判断用 */
    fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it).host }.getOrNull() }

    /** 等到允许发请求为止；冷却中直接抛 IOException（会被 Fails.of 归到网络/风控） */
    fun await(url: String) {
        val (host, key) = keyOf(url)
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        val identity = path.startsWith(IDENTITY_PATH)
        val now = System.currentTimeMillis()
        if (!identity) {
            val c = cools[key]
            if (c != null) {
                val leftMs: Long
                synchronized(c) {
                    leftMs = c.until - now
                }
                if (leftMs > 0) {
                    val left = (leftMs / 1000).coerceAtLeast(1)
                    throw IOException("$host ${key.substringAfter('|')} 风控冷却中，还剩 ${left}s")
                }
            }
        }
        val b = pace.getOrPut(host) { Bucket() }
        val waitMs: Long
        synchronized(b) {
            waitMs = b.lastAt + intervalOf(host) - now
            if (waitMs <= 0) {
                b.lastAt = now
                return
            }
        }
        if (waitMs > 0) {
            try {
                Thread.sleep(waitMs)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("$host 限速等待被中断", e)
            }
            synchronized(b) { b.lastAt = System.currentTimeMillis() }
            // 只有明显等待才打日志，正常节流（<200ms）不刷屏
            if (waitMs >= 200) YLog.i("rate", "$host 限速等待 ${waitMs}ms")
        }
    }

    /** 收到响应后更新状态：风控码进该接口族的冷却，正常码清零 */
    fun note(url: String, code: Int) {
        val (host, key) = keyOf(url)
        val c = cools.getOrPut(key) { Cool() }
        when (code) {
            403, 412, 418, 429 -> {
                val fam = key.substringAfter('|')
                val cool: Long
                synchronized(c) {
                    c.strikes += 1
                    val base = BASE_COOLDOWN_MS shl (c.strikes - 1).coerceIn(0, 5)
                    cool = base.coerceAtMost(MAX_COOLDOWN_MS)
                    c.until = System.currentTimeMillis() + cool
                }
                YLog.w("rate", "$host $fam 被风控（HTTP $code），该族冷却 ${cool / 1000}s（第 ${c.strikes} 次）")
                RiskSignal.fire(host, code)
            }
            in 200..399 -> synchronized(c) {
                val nowMs = System.currentTimeMillis()
                if (nowMs < c.until) {
                    // 冷却期里的成功不能给整族减刑：同一族里 acc/info 通了、arc/search 仍 412 时，
                    // 若被 info 那次 2xx 清零，search 会按「第 1 次」重开 20s，本该 20 秒好的拖到 49 秒
                    YLog.i(
                        "rate",
                        "$host ${key.substringAfter('|')} 同族另一条路径成功，冷却继续（还剩 ${(c.until - nowMs) / 1000 + 1}s）",
                    )
                } else {
                    if (c.strikes > 0) YLog.i("rate", "$host ${key.substringAfter('|')} 恢复正常（原连踩 ${c.strikes} 次）")
                    c.strikes = 0
                    c.until = 0
                }
            }
        }
    }
}

/**
 * 风控信号：某个域名收到 403/412/418/429 时广播一次。
 * `:core` 不能反向依赖 `:data`（Buvid 在 data 里），所以只给注册口，谁需要自愈谁自己挂。
 */
object RiskSignal {

    private val listeners = CopyOnWriteArrayList<(String, Int) -> Unit>()

    fun add(listener: (host: String, code: Int) -> Unit) {
        listeners.add(listener)
    }

    fun fire(host: String, code: Int) {
        listeners.forEach { runCatching { it(host, code) } }
    }
}

/**
 * 真正接进 OkHttp 的那一层，放最前面。
 * Range 探测（NodeProbe，一次只打 2 字节）跳过限速：它要尽快淘汰死节点，本身也不构成压力。
 */
object PacingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val isRangeProbe = req.header("Range") == "bytes=0-1"
        if (!isRangeProbe) HostGate.await(url)
        val resp = chain.proceed(req)
        if (!isRangeProbe) HostGate.note(url, resp.code)
        return resp
    }
}
