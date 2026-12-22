package com.yanchi.music.core.network

import com.yanchi.music.core.log.YLog
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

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

    /**
     * 同时在飞上限，运行时可改（设置页 → 网络节奏）。
     * 32 是「兜住极端堆积」的安全网，不是日常节流——26 源搜索本身不排队，
     * 真正的防风控靠 [HostGate] 的按域名间隔；设 8/16 时一轮搜索要排 4–6 波（模拟器实测 20s+），体验代价太大。
     * 现在由 [GatePrefs] 在启动时推入，默认 48。
     */
    @Volatile
    var limit: Int = GatePrefs.DEFAULT_CONCURRENCY

    private const val MAX_WAIT_MS = 6_000L

    /**
     * 为什么不再用 `Semaphore(MAX_CONCURRENT)`：信号量的容量是构造时定死的，
     * 想改上限就得重建，而重建瞬间在飞的 permit 会错乱（release 到新实例上，计数就飘了）。
     * 这里用「计数 + 条件变量」，上限是个普通字段，改它下一轮 acquire 立刻按新值判。
     */
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()

    /** 受 [lock] 保护的当前在飞数 */
    private var inFlight = 0

    /** 当前排队数，只给日志和自检用 */
    private val waiting = AtomicInteger(0)

    /** 当前在飞数（近似值，仅诊断） */
    fun inFlight(): Int = lock.withLockValue { inFlight }

    fun waitingCount(): Int = waiting.get()

    private inline fun <T> ReentrantLock.withLockValue(block: () -> T): T {
        lock()
        return try {
            block()
        } finally {
            unlock()
        }
    }

    /**
     * 拿一个并发位。返回值必须传回 [release]。
     * 等不到就直接放行（[acquired]=false），避免整条链路被闸门拖死。
     */
    fun acquire(): Boolean {
        val t0 = System.currentTimeMillis()
        lock.lock()
        try {
            if (inFlight < limit) {
                inFlight += 1
                return true
            }
        } finally {
            lock.unlock()
        }

        waiting.incrementAndGet()
        var got = false
        try {
            lock.lock()
            try {
                var leftNs = TimeUnit.MILLISECONDS.toNanos(MAX_WAIT_MS)
                while (leftNs > 0) {
                    // 每轮都重读 limit：排队期间用户在设置里拧大阀门，应该立刻吃到红利
                    if (inFlight < limit) {
                        inFlight += 1
                        got = true
                        return true
                    }
                    leftNs = cond.awaitNanos(leftNs)
                }
            } finally {
                lock.unlock()
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            waiting.decrementAndGet()
        }

        // 等不到就放行但不占位（got=false，调用方不会 release）
        val waited = System.currentTimeMillis() - t0
        if (waited >= 300L) {
            YLog.i("gate", "并发已满（上限 $limit），排队 ${waited}ms 仍未拿到，直接放行")
        }
        return false
    }

    fun release() {
        lock.lock()
        try {
            if (inFlight > 0) inFlight -= 1
            cond.signal()
        } finally {
            lock.unlock()
        }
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
