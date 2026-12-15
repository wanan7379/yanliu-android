package com.yanchi.music.core.network

import com.yanchi.music.core.log.YLog
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 按域名限速 + 被风控后冷却。
 *
 * 为什么要有：
 * 一轮搜索会同时向 26 个源发请求；一首歌取不到流时，`resolveWithFallback` 还会拿「歌名+歌手」
 * 挨个源再搜一遍（每个源 = 一次 search + 一次 resolve）。用户快速点下一首、来回换源时，
 * 同一个站点几秒内能被点十几次——B站 412、网易云 -462、荔枝 403 这类就是被这么触发的。
 *
 * 规则（都是保守值，宁可慢半秒也不要被标记）：
 * - 同一域名两次请求之间至少间隔 [MIN_INTERVAL_MS]（≈8 次/秒），第一次不等待；
 * - 收到 403/412/418/429 立刻让这个域名进入冷却：20s 起，连续踩到就翻倍，最长 10 分钟；
 * - 冷却期内该域名的请求直接失败（当成网络/风控失败往上抛），不再打站点；
 * - 2xx/3xx 一次就把 strike 清零，恢复正常节奏。
 *
 * 为什么放在 OkHttp 拦截器里：源层 31 个实现各自手写 Request，逐个加限速一定会漏；
 * 拦截器是唯一的必经之路。播放音频不走这里（ExoPlayer 用 media3 的 HttpDataSource），
 * 所以限速不会拖慢听歌，只作用在搜索/取流/歌词这些会触发风控的接口上。
 */
object HostGate {

    /** 同域名最小间隔：8 次/秒。真被限流时先调大这里，而不是去改各个源 */
    private const val MIN_INTERVAL_MS = 120L

    private const val BASE_COOLDOWN_MS = 20_000L
    private const val MAX_COOLDOWN_MS = 10 * 60_000L

    private class Bucket {
        var lastAt: Long = 0
        var strikes: Int = 0
        var cooldownUntil: Long = 0
    }

    private val buckets = ConcurrentHashMap<String, Bucket>()

    private fun bucket(host: String) = buckets.getOrPut(host) { Bucket() }

    /** 该域名是否还在冷却（给上层跳过它用，避免白跑一趟再报错） */
    fun cooling(host: String): Boolean {
        val b = buckets[host] ?: return false
        return synchronized(b) { b.cooldownUntil > System.currentTimeMillis() }
    }

    /** 从 URL 拿域名，给「跳过冷却中的源」这类判断用 */
    fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it).host }.getOrNull() }

    /** 等到允许发请求为止；冷却中直接抛 IOException（会被 Fails.of 归到网络/风控） */
    fun await(host: String) {
        val b = bucket(host)
        val now = System.currentTimeMillis()
        val waitMs: Long
        synchronized(b) {
            if (b.cooldownUntil > now) {
                val left = ((b.cooldownUntil - now) / 1000).coerceAtLeast(1)
                throw IOException("$host 风控冷却中，还剩 ${left}s")
            }
            waitMs = b.lastAt + MIN_INTERVAL_MS - now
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

    /** 收到响应后更新状态：风控码进冷却，正常码清零 */
    fun note(host: String, code: Int) {
        val b = bucket(host)
        when (code) {
            403, 412, 418, 429 -> synchronized(b) {
                b.strikes += 1
                val base = BASE_COOLDOWN_MS shl (b.strikes - 1).coerceIn(0, 5)
                val cool = base.coerceAtMost(MAX_COOLDOWN_MS)
                b.cooldownUntil = System.currentTimeMillis() + cool
                YLog.w("rate", "$host 被风控（HTTP $code），冷却 ${cool / 1000}s（第 ${b.strikes} 次）")
            }
            in 200..399 -> synchronized(b) {
                if (b.strikes > 0) YLog.i("rate", "$host 恢复正常（原连踩 ${b.strikes} 次）")
                b.strikes = 0
                b.cooldownUntil = 0
            }
        }
    }
}

/**
 * 真正接进 OkHttp 的那一层。放在最前面，保证默认头、Cookie 注入之前就已经排好队。
 * Range 探测（NodeProbe 的 1.2 秒预算）跳过限速：它是拿死节点开刀用的，晚 120ms 就白探了，
 * 而且一次只对每条候选打 2 字节，本身不构成压力。
 */
object PacingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val host = req.url.host
        val isRangeProbe = req.header("Range") == "bytes=0-1"
        if (!isRangeProbe) HostGate.await(host)
        val resp = chain.proceed(req)
        if (!isRangeProbe) HostGate.note(host, resp.code)
        return resp
    }
}
