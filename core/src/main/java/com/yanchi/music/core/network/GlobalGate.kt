package com.yanchi.music.core.network

import com.yanchi.music.core.log.YLog
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 全局并发闸：不管打哪个域名，同时在飞的请求最多 [MAX_CONCURRENT] 个。
 *
 * `HostGate` 只按域名串行，挡不住「26 个源同时开火」这种跨域名一起冲的场景：
 * 一台手机在 1 秒里向 26 个站点各打一发，看着每个站点都没超速，但整体流量曲线
 * 很扎眼，风控那边照样能把你当成爬虫。取流回退（一首歌最多试 6 个源）更狠，
 * 每源一次 search + 一次 resolve。
 *
 * 规则：
 * - 同时最多 [MAX_CONCURRENT] 个在飞，多出来的排队；
 * - 排队最多等 [MAX_WAIT_MS]，等不到就直接放行 —— 宁可偶发多一个请求，
 *   也不能因为闸门把整条搜索链路堵死（那会表现为「一直转圈」）；
 * - 排队超过 300ms 才打日志，正常情况下一行都不刷。
 *
 * 放在 [PacingInterceptor] 外层：先进闸，再按域名限速，最后才发请求。
 * 播放音频/视频不走 OkHttp（media3 的 HttpDataSource），所以不会因为闸门卡住听歌看片。
 */
object GlobalGate {

    /** 同时在飞上限：32 是「兜住极端堆积」的安全网，不是日常节流 —— 26 源搜索本身不排队，
     *  真正的防风控靠 [HostGate] 的按域名间隔；设 8/16 时一轮搜索要排 4–6 波（模拟器实测 20s+），体验代价太大 */
    private const val MAX_CONCURRENT = 32

    private const val MAX_WAIT_MS = 6_000L

    private val permits = Semaphore(MAX_CONCURRENT, true)

    /** 当前排队数，只给日志和自检用 */
    private val waiting = AtomicInteger(0)

    /** 当前在飞数（近似值，仅诊断） */
    fun inFlight(): Int = MAX_CONCURRENT - permits.availablePermits()

    fun waitingCount(): Int = waiting.get()

    /**
     * 拿一个并发位。返回值必须传回 [release]。
     * 等不到就直接放行（[acquired]=false），避免整条链路被闸门拖死。
     */
    fun acquire(): Boolean {
        if (permits.tryAcquire()) return true
        waiting.incrementAndGet()
        val t0 = System.currentTimeMillis()
        val got = try {
            permits.tryAcquire(MAX_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            waiting.decrementAndGet()
        }
        val waited = System.currentTimeMillis() - t0
        if (waited >= 300L) {
            YLog.i("gate", if (got) "并发已满，排队 ${waited}ms 后放行" else "并发已满，排队 ${waited}ms 仍未拿到，直接放行")
        }
        return got
    }

    fun release() {
        permits.release()
    }
}

/** 把 [GlobalGate] 挂到 OkHttp 上。Range 探测（1 字节）不计入，探针本来就很轻 */
object ConcurrencyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val isRangeProbe = req.header("Range") == "bytes=0-1"
        if (isRangeProbe) return chain.proceed(req)
        val got = GlobalGate.acquire()
        try {
            return chain.proceed(req)
        } finally {
            if (got) GlobalGate.release()
        }
    }
}
