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
 * 为什么要有：
 * 一轮搜索会同时向 26 个源发请求；一首歌取不到流时，`resolveWithFallback` 还会拿「歌名+歌手」
 * 挨个源再搜一遍（每个源 = 一次 search + 一次 resolve）。用户快速点下一首、来回换源时，
 * 同一个站点几秒内能被点十几次——B站 412、网易云 -462、荔枝 403 这类就是被这么触发的。
 *
 * 2026-12-15 真机日志改了三处（原来「整域名冷却」是错的）：
 * - 原来一个 412 就让 `api.bilibili.com` 整个冷却 20s，于是弹幕、评论、搜索、UP 主页、
 *   连 `x/frontend/finger/spi`（取 buvid3/4 的那条）一起被挡；spi 被挡 → buvid 拿不到 →
 *   后续请求更容易 412 → 自锁到 10 分钟。真机日志就是 `[rate] api.bilibili.com 被风控…冷却 20s`
 *   紧跟两条 `[bilibili] spi 请求失败，buvid 用缓存 null`、`[space] 账号信息与投稿都为空`。
 *   所以冷却粒度改成 **host + 接口族**（路径前两段，`x/web-interface`、`x/player`、`x/space`…）：
 *   一个接口被踩，只锁它自己那一族，别族照常。
 * - 身份类请求（`/x/frontend/finger/`）**不受冷却约束**，只排队限速：它是解 412 的钥匙，
 *   锁掉它就等于永久自锁。
 * - B 站单独降速到 3 次/秒（[SLOW_HOST_INTERVAL_MS]）。120ms≈8 次/秒对 web 接口太激进，
 *   正常浏览远低于这个频率。
 *
 * 规则：
 * - 同一域名两次请求之间至少间隔 [MIN_INTERVAL_MS]（B 站 300ms），第一次不等待；
 * - 收到 403/412/418/429 让「该域名的这一族接口」进入冷却：20s 起，连续踩到就翻倍，最长 10 分钟；
 * - 冷却期内该族请求直接失败（当成风控失败往上抛），不再打站点；
 * - 2xx/3xx 一次就把那一族的 strike 清零；
 * - 命中风控码时额外发一次 [RiskSignal]，给上层做自愈（B 站那边是丢掉 buvid 缓存重取）。
 *
 * 为什么放在 OkHttp 拦截器里：源层 31 个实现各自手写 Request，逐个加限速一定会漏；
 * 拦截器是唯一的必经之路。播放音频不走这里（ExoPlayer 用 media3 的 HttpDataSource），
 * 所以限速不会拖慢听歌，只作用在搜索/取流/歌词这些会触发风控的接口上。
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
     * 接口族：取到第三段 —— `/x/web-interface/search/type` -> `x/web-interface/search`，
     * `/x/web-interface/ranking/v2` -> `x/web-interface/ranking`，`/x/frontend/finger/spi` -> `x/frontend/finger`。
     * 只取到第二段的话，一次搜索 412 会把同前缀的排行榜（视频流首屏）一起锁掉；
     * 到第三段刚好是「一个具体接口」，不影响别的接口。
     */
    private fun familyOf(path: String): String {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        return when {
            parts.size >= 3 && parts[0] == "x" -> "x/${parts[1]}/${parts[2]}"
            parts.size >= 2 && parts[0] == "x" -> "x/${parts[1]}"
            // 非 B 站：取前两段。原来只取第一段，于是荔枝的 `/vodapi/search`、`/vodapi/voice/info`、
            // `/vodapi/user` 全归成 `vodapi` 一族——取流一次 403 就把搜索、主播页一起锁 20s。
            // 荔枝本来就是按接口分别风控的（搜索放行、取流才拒），粒度到第二段才对得上。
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
                    // 冷却期里的成功不能给整族减刑。`x/space/wbi` 一族里 `acc/info` 和 `arc/search`
                    // 是两个请求：2026-12-27 21:17 真机日志就是 info 通了、search 412，
                    // 而 info 那次 2xx 把冷却和连踩计数一起清零，于是 search 再 412 又按「第 1 次」
                    // 重新开 20s —— 本该 20 秒好的东西，硬生生拖到 49 秒。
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
 *
 * `:core` 不能反向依赖 `:data`（Buvid 在 data 里），所以只给一个注册口：
 * 谁需要自愈谁自己挂上去。现在挂的是 B 站的身份缓存（被打就丢掉 buvid、下次重取）。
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
 * 真正接进 OkHttp 的那一层。放在最前面，保证默认头、Cookie 注入之前就已经排好队。
 * Range 探测（NodeProbe 的 1.2 秒预算）跳过限速：它是拿死节点开刀用的，晚 120ms 就白探了，
 * 而且一次只对每条候选打 2 字节，本身不构成压力。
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
